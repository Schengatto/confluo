package it.farnararo.confluo.data

import android.content.Context
import android.util.Log
import it.farnararo.confluo.model.BridgeCategory
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.BridgeNetworkDetector
import it.farnararo.confluo.model.BridgeStatus
import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.InitialSyncState
import it.farnararo.confluo.model.MERGED_CHATS_ACCOUNT_DATA_TYPE
import it.farnararo.confluo.model.MergedChatGroup
import it.farnararo.confluo.model.MergedChatsPayload
import it.farnararo.confluo.model.MessageKind
import it.farnararo.confluo.model.ReactionCount
import it.farnararo.confluo.model.SendStatus
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.model.UserSearchHit
import it.farnararo.confluo.model.applyAutoMerge
import it.farnararo.confluo.model.extractAutoMergeKeysForRooms
import it.farnararo.confluo.model.isInvalidSingleWordHandleGroup
import it.farnararo.confluo.widget.InboxWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.UUID
import org.matrix.rustcomponents.sdk.AttachmentKind
import org.matrix.rustcomponents.sdk.AudioInfo
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.CreateRoomParameters
import org.matrix.rustcomponents.sdk.EmbeddedEventDetails
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.EventSendState
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.FileInfo
import org.matrix.rustcomponents.sdk.HttpPusherData
import org.matrix.rustcomponents.sdk.ImageInfo
import org.matrix.rustcomponents.sdk.InReplyToDetails
import org.matrix.rustcomponents.sdk.LatestEventValue
import org.matrix.rustcomponents.sdk.MediaSource
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.PushFormat
import org.matrix.rustcomponents.sdk.PusherIdentifiers
import org.matrix.rustcomponents.sdk.PusherKind
import org.matrix.rustcomponents.sdk.ReceiptType
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomList
import org.matrix.rustcomponents.sdk.RoomListDynamicEntriesController
import org.matrix.rustcomponents.sdk.RoomListEntriesDynamicFilterKind
import org.matrix.rustcomponents.sdk.RoomListEntriesListener
import org.matrix.rustcomponents.sdk.RoomListEntriesUpdate
import org.matrix.rustcomponents.sdk.RoomListService
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomVisibility
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.SyncServiceState
import org.matrix.rustcomponents.sdk.SyncServiceStateObserver
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.matrix.rustcomponents.sdk.TimelineListener
import org.matrix.rustcomponents.sdk.UploadParameters
import org.matrix.rustcomponents.sdk.UploadSource
import org.matrix.rustcomponents.sdk.VerificationState
import org.matrix.rustcomponents.sdk.messageEventContentFromMarkdown
import java.io.File
import java.util.Locale
import java.time.Duration

/** app_id dei pusher Matrix registrati da Confluo. */
const val PUSHER_APP_ID = "it.farnararo.confluo"
private const val ROOM_PAGE_SIZE = 80
private const val MAX_ROOM_PAGES = 10
private const val INITIAL_SYNC_AUTO_READ_WINDOW_MS = 180_000L

internal fun effectiveUnreadCount(rawUnreadCount: Int, isLatestFromMe: Boolean): Int {
    return if (isLatestFromMe) 0 else rawUnreadCount.coerceAtLeast(0)
}

internal fun findOwnBridgeGhostIds(
    dmGhostsByNetwork: Map<BridgeNetwork, List<Set<String>>>,
): Set<String> {
    val result = mutableSetOf<String>()
    for ((_, roomGhostSets) in dmGhostsByNetwork) {
        if (roomGhostSets.size < 2) continue
        val counts = mutableMapOf<String, Int>()
        for (ghosts in roomGhostSets) {
            for (uid in ghosts) {
                counts[uid] = (counts[uid] ?: 0) + 1
            }
        }
        for ((uid, count) in counts) {
            if (count >= 2) result.add(uid)
        }
    }
    return result
}

class MatrixClientManager(
    private val context: Context,
    private val sessionStore: SessionStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clientMutex = Mutex()
    private val contactNameResolver = ContactNameResolver(context)
    private val roomCacheStore = RoomCacheStore(context)

    val deviceContacts: List<it.farnararo.confluo.model.DeviceContact>
        get() = contactNameResolver.getDeviceContacts()

    fun refreshContacts() {
        contactNameResolver.clearCache()
        scheduleRoomRefresh()
    }

    private var client: Client? = null
    private var syncService: SyncService? = null
    private var roomListService: RoomListService? = null
    private var allRoomsList: RoomList? = null
    private var roomListController: RoomListDynamicEntriesController? = null
    private var loadedRoomPages = 1

    private companion object {
        const val ROOM_PAGE_SIZE = 150
        const val MAX_ROOM_PAGES = 10
        val mergeJson = Json { ignoreUnknownKeys = true }
    }

    private val _mergedPayload = MutableStateFlow(MergedChatsPayload())
    val mergedPayload: StateFlow<MergedChatsPayload> = _mergedPayload.asStateFlow()

    private val autoMarkedOwnReadTimestamps = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val initialSyncAutoReadDeadlines = java.util.concurrent.ConcurrentHashMap<BridgeNetwork, Long>()
    private val ownBridgeGhostIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val dmRoomNonBotMembersCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Set<String>>>()
    private var syncStateHandle: TaskHandle? = null
    private var roomEntriesHandle: TaskHandle? = null
    private val attemptedAutoJoinRooms = mutableSetOf<String>()
    private val pendingAutoJoinQueue = ArrayDeque<Room>()
    private val pendingAutoJoinNetworks = mutableMapOf<String, BridgeNetwork>()
    private var autoJoinTotalCount = 0
    private var autoJoinCompletedCount = 0
    private var autoJoinJob: Job? = null
    private var hasCompletedInitialRoomRefresh = false

    private val rawRooms = mutableListOf<Room>()
    private val hiddenLeavingRoomIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val refreshLock = Any()
    private var refreshJob: Job? = null
    private var refreshDirty = false
    private var syncRetryJob: Job? = null
    private var syncRetryCount = 0

    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    private val _currentUserId = MutableStateFlow<String?>(null)
    val currentUserId: StateFlow<String?> = _currentUserId.asStateFlow()

    private val _homeserverDomain = MutableStateFlow("")
    val homeserverDomain: StateFlow<String> = _homeserverDomain.asStateFlow()

    private val _syncStatus = MutableStateFlow(SyncStatus.DISCONNECTED)
    val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

    private val _rooms = MutableStateFlow<List<ChatRoomSummary>>(emptyList())
    val rooms: StateFlow<List<ChatRoomSummary>> = _rooms.asStateFlow()

    private val _bridgeStatuses = MutableStateFlow<List<BridgeStatus>>(emptyList())
    val bridgeStatuses: StateFlow<List<BridgeStatus>> = _bridgeStatuses.asStateFlow()

    private val _initialSyncState = MutableStateFlow(InitialSyncState())
    val initialSyncState: StateFlow<InitialSyncState> = _initialSyncState.asStateFlow()

    private val disconnectedBridges = MutableStateFlow<Set<BridgeNetwork>>(emptySet())

    private val _recoveryState = MutableStateFlow("UNKNOWN")
    val recoveryState: StateFlow<String> = _recoveryState.asStateFlow()

    private val _verificationState = MutableStateFlow("UNKNOWN")
    val verificationState: StateFlow<String> = _verificationState.asStateFlow()

    suspend fun tryRestoreSession(): Boolean = clientMutex.restoreUnlessAttached(isAttached = { client != null }) {
        withContext(Dispatchers.IO) {
            val saved = sessionStore.loadSession() ?: return@withContext false
            try {
                val builtClient = buildClient(saved.homeserverUrl, discover = false)
                builtClient.restoreSession(saved)
                attachClient(builtClient)
                true
            } catch (err: Exception) {
                Log.w("ConfluoMatrix", "tryRestoreSession failed", err)
                false
            }
        }
    }

    suspend fun login(
        homeserverUrl: String,
        username: String,
        password: String,
    ): Result<Unit> = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            syncRetryJob?.cancel()
            syncRetryJob = null
            syncRetryCount = 0
            runCatching {
                val server = homeserverUrl.trim().removeSuffix("/")
                require(server.isNotEmpty()) { "Inserisci il server Matrix" }
                // Un nuovo login crea una nuova sessione/device: rimuovi eventuali residui
                // dello store SQLite precedente che farebbero fallire builtClient.login().
                clearLocalMatrixStores()
                val builtClient = buildClient(server)
                builtClient.login(
                    username = username.trim(),
                    password = password,
                    initialDeviceName = "Confluo Android",
                    deviceId = null,
                )
                sessionStore.saveSession(builtClient.session())
                attachClient(builtClient)
            }.onFailure { err ->
                Log.e("ConfluoMatrix", "Login failed", err)
            }
        }
    }

    suspend fun logout() = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            teardownClientAndClearCaches(logoutFromServer = true)
        }
    }

    suspend fun clearCacheAndResync(): Result<Unit> = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                teardownClientAndClearCaches(logoutFromServer = false)
                contactNameResolver.clearCache()
                val saved = sessionStore.loadSession()
                    ?: error("Nessuna sessione salvata")
                val builtClient = buildClient(saved.homeserverUrl, discover = false)
                builtClient.restoreSession(saved)
                attachClient(builtClient)
            }.onFailure { err ->
                Log.e("ConfluoMatrix", "clearCacheAndResync failed", err)
            }
        }
    }

    private suspend fun teardownClientAndClearCaches(logoutFromServer: Boolean) {
        syncRetryJob?.cancel()
        syncRetryJob = null
        syncRetryCount = 0
        runCatching {
            syncStateHandle?.cancel()
            roomEntriesHandle?.cancel()
            syncService?.stop()
            if (logoutFromServer) {
                client?.logout()
            }
        }
        syncStateHandle = null
        roomEntriesHandle = null
        roomListController = null
        loadedRoomPages = 1
        allRoomsList = null
        roomListService = null
        syncService = null
        client = null
        rawRooms.clear()
        hiddenLeavingRoomIds.clear()
        autoJoinJob?.cancel()
        autoJoinJob = null
        initialSyncAutoReadDeadlines.clear()
        synchronized(attemptedAutoJoinRooms) {
            attemptedAutoJoinRooms.clear()
            pendingAutoJoinQueue.clear()
            pendingAutoJoinNetworks.clear()
            autoJoinTotalCount = 0
            autoJoinCompletedCount = 0
        }
        hasCompletedInitialRoomRefresh = false
        _rooms.value = emptyList()
        _mergedPayload.value = MergedChatsPayload()
        _syncStatus.value = SyncStatus.DISCONNECTED
        _initialSyncState.value = InitialSyncState()
        if (logoutFromServer) {
            disconnectedBridges.value = emptySet()
            _bridgeStatuses.value = emptyList()
            _currentUserId.value = null
            _isLoggedIn.value = false
            _recoveryState.value = "UNKNOWN"
            _verificationState.value = "UNKNOWN"
            sessionStore.clearSession()
        }
        roomCacheStore.clear()
        clearLocalMatrixStores()
    }

    private fun clearLocalMatrixStores() {
        File(context.filesDir, "matrix_data").deleteRecursively()
        File(context.cacheDir, "matrix_cache").deleteRecursively()
    }

    /**
     * Al login accetta sia un nome server (example.com, risolto via .well-known) sia un URL completo.
     * Al ripristino usa l'URL salvato senza scoperta, così funziona anche offline.
     */
    private suspend fun buildClient(serverNameOrUrl: String, discover: Boolean = true): Client {
        val dataDir = File(context.filesDir, "matrix_data").apply { mkdirs() }
        val cacheDir = File(context.cacheDir, "matrix_cache").apply { mkdirs() }
        val builder = ClientBuilder()
        return (if (discover) builder.serverNameOrHomeserverUrl(serverNameOrUrl) else builder.homeserverUrl(serverNameOrUrl))
            .sessionPaths(dataDir.absolutePath, cacheDir.absolutePath)
            .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.DISCOVER)
            .autoEnableCrossSigning(true)
            .autoEnableBackups(true)
            .build()
    }

    private suspend fun attachClient(builtClient: Client) {
        client = builtClient
        val uid = runCatching { builtClient.userId() }.getOrNull()
        _currentUserId.value = uid
        _homeserverDomain.value = runCatching { builtClient.userIdServerName() }.getOrNull()
            ?: uid?.substringAfter(":", "").orEmpty()
        _isLoggedIn.value = true
        _syncStatus.value = SyncStatus.CONNECTING
        hasCompletedInitialRoomRefresh = false
        val cachedRooms = roomCacheStore.loadRooms()
        if (cachedRooms.isNotEmpty()) {
            _rooms.value = cachedRooms
        }
        refreshInitialSyncState()

        refreshEncryptionStatus(builtClient)
        loadAndSyncMergedChats(builtClient)
        disconnectedBridges.value = sessionStore.loadDisconnectedBridges()
            .mapNotNull { name -> BridgeNetwork.entries.firstOrNull { it.name == name } }
            .toSet()
        updateBridgeStatuses(cachedRooms)

        val sync = builtClient.syncService().finish()
        syncService = sync

        syncStateHandle = sync.state(object : SyncServiceStateObserver {
            override fun onUpdate(state: SyncServiceState) {
                Log.d("ConfluoMatrix", "SyncService state -> $state")
                val mapped = when (state) {
                    SyncServiceState.IDLE -> SyncStatus.CONNECTING
                    SyncServiceState.RUNNING -> SyncStatus.RUNNING
                    SyncServiceState.TERMINATED -> SyncStatus.DISCONNECTED
                    SyncServiceState.ERROR -> SyncStatus.ERROR
                    SyncServiceState.OFFLINE -> SyncStatus.OFFLINE
                }
                _syncStatus.value = mapped
                refreshInitialSyncState()
                if (state == SyncServiceState.RUNNING) {
                    syncRetryCount = 0
                    syncRetryJob?.cancel()
                } else if (state == SyncServiceState.ERROR && _isLoggedIn.value && syncRetryCount < 5) {
                    val attempt = ++syncRetryCount
                    syncRetryJob?.cancel()
                    syncRetryJob = scope.launch {
                        delay(3000L * attempt)
                        if (_isLoggedIn.value && _syncStatus.value == SyncStatus.ERROR) {
                            Log.d("ConfluoMatrix", "Retrying syncService.start() (attempt $attempt)")
                            runCatching { syncService?.start() }
                                .onFailure { Log.w("ConfluoMatrix", "Sync retry failed", it) }
                        }
                    }
                }
            }
        })

        val rls = sync.roomListService()
        roomListService = rls
        val roomsList = rls.allRooms()
        allRoomsList = roomsList

        loadedRoomPages = 1
        val result = roomsList.entriesWithDynamicAdapters(
            pageSize = ROOM_PAGE_SIZE.toUInt(),
            listener = object : RoomListEntriesListener {
                override fun onUpdate(roomEntriesUpdate: List<RoomListEntriesUpdate>) {
                    applyRoomListUpdates(roomEntriesUpdate)
                }
            },
        )
        val controller = result.controller()
        roomListController = controller
        roomEntriesHandle = result.entriesStream()
        controller.setFilter(
            RoomListEntriesDynamicFilterKind.All(
                listOf(
                    RoomListEntriesDynamicFilterKind.NonLeft,
                    RoomListEntriesDynamicFilterKind.NonSpace,
                ),
            ),
        )

        sync.start()
    }

    /**
     * Registra sul homeserver un pusher HTTP che invia le notifiche al gateway Matrix
     * (es. ntfy: https://ntfy.example.com/_matrix/push/v1/notify) con pushkey = endpoint UnifiedPush.
     */
    suspend fun registerPusher(endpoint: String, gatewayUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        runCatching {
            c.setPusher(
                identifiers = PusherIdentifiers(pushkey = endpoint, appId = PUSHER_APP_ID),
                kind = PusherKind.Http(
                    HttpPusherData(url = gatewayUrl, format = PushFormat.EVENT_ID_ONLY, defaultPayload = null),
                ),
                appDisplayName = "Confluo",
                deviceDisplayName = "Confluo Android",
                profileTag = null,
                lang = Locale.getDefault().toLanguageTag(),
                append = false,
            )
        }
    }

    suspend fun unregisterPusher(endpoint: String): Result<Unit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        runCatching {
            c.deletePusher(PusherIdentifiers(pushkey = endpoint, appId = PUSHER_APP_ID))
        }
    }

    private fun refreshEncryptionStatus(c: Client) {
        runCatching {
            val enc = c.encryption()
            _recoveryState.value = when (enc.recoveryState()) {
                RecoveryState.ENABLED -> "ENABLED"
                RecoveryState.DISABLED -> "DISABLED"
                RecoveryState.INCOMPLETE -> "INCOMPLETE"
                RecoveryState.UNKNOWN -> "UNKNOWN"
            }
            _verificationState.value = when (enc.verificationState()) {
                VerificationState.VERIFIED -> "VERIFIED"
                VerificationState.UNVERIFIED -> "UNVERIFIED"
                VerificationState.UNKNOWN -> "UNKNOWN"
            }
        }
    }

    suspend fun recoverEncryption(recoveryKey: String): Result<Unit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        runCatching {
            c.encryption().recover(recoveryKey.trim())
            refreshEncryptionStatus(c)
        }
    }

    private fun applyRoomListUpdates(updates: List<RoomListEntriesUpdate>) {
        synchronized(rawRooms) {
            Log.d("ConfluoMatrix", "applyRoomListUpdates: updates=${updates.size}, rawBefore=${rawRooms.size}")
            for (update in updates) {
                when (update) {
                    is RoomListEntriesUpdate.Reset -> {
                        rawRooms.clear()
            hiddenLeavingRoomIds.clear()
                        rawRooms.addAll(update.values)
                    }
                    is RoomListEntriesUpdate.Append -> rawRooms.addAll(update.values)
                    is RoomListEntriesUpdate.PushBack -> rawRooms.add(update.value)
                    is RoomListEntriesUpdate.PushFront -> rawRooms.add(0, update.value)
                    is RoomListEntriesUpdate.Insert -> {
                        val idx = update.index.toInt().coerceIn(0, rawRooms.size)
                        rawRooms.add(idx, update.value)
                    }
                    is RoomListEntriesUpdate.Set -> {
                        val idx = update.index.toInt()
                        if (idx in rawRooms.indices) rawRooms[idx] = update.value
                    }
                    is RoomListEntriesUpdate.Remove -> {
                        val idx = update.index.toInt()
                        if (idx in rawRooms.indices) rawRooms.removeAt(idx)
                    }
                    is RoomListEntriesUpdate.PopBack -> if (rawRooms.isNotEmpty()) rawRooms.removeAt(rawRooms.lastIndex)
                    is RoomListEntriesUpdate.PopFront -> if (rawRooms.isNotEmpty()) rawRooms.removeAt(0)
                    is RoomListEntriesUpdate.Truncate -> {
                        val len = update.length.toInt()
                        while (rawRooms.size > len) rawRooms.removeAt(rawRooms.lastIndex)
                    }
                    is RoomListEntriesUpdate.Clear -> rawRooms.clear()
                }
            }
        }
        val shouldLoadNextPage = synchronized(rawRooms) {
            if (rawRooms.size >= loadedRoomPages * ROOM_PAGE_SIZE && loadedRoomPages < MAX_ROOM_PAGES) {
                loadedRoomPages++
                true
            } else {
                false
            }
        }
        if (shouldLoadNextPage) {
            scope.launch {
                runCatching { roomListController?.addOnePage() }
                    .onFailure { Log.w("ConfluoMatrix", "addOnePage failed", it) }
            }
        }
        scheduleRoomRefresh()
    }

    private fun scheduleRoomRefresh() {
        synchronized(refreshLock) {
            refreshDirty = true
            if (refreshJob?.isActive == true) return
            refreshJob = scope.launch {
                while (true) {
                    synchronized(refreshLock) {
                        if (!refreshDirty) {
                            refreshJob = null
                            return@launch
                        }
                    }
                    delay(250)
                    synchronized(refreshLock) {
                        refreshDirty = false
                    }
                    refreshRoomsOnce()
                }
            }
        }
    }

    private suspend fun refreshRoomsOnce() {
            val snapshot = synchronized(rawRooms) { rawRooms.toList() }
            val joinedRooms = mutableListOf<Room>()
            val pendingBridgeInvites = mutableListOf<Pair<Room, BridgeNetwork>>()
            val domain = _homeserverDomain.value
            for (room in snapshot) {
                val roomId = room.id()
                val membership = runCatching { room.membership() }.getOrNull()
                if (roomId in hiddenLeavingRoomIds) {
                    if (membership != null && membership != Membership.JOINED) {
                        hiddenLeavingRoomIds.remove(roomId)
                    }
                    continue
                }
                if (membership == Membership.INVITED) {
                    val inviteNetwork = detectBridgeInviteNetwork(room, domain)
                    if (inviteNetwork != null && inviteNetwork !in disconnectedBridges.value) {
                        pendingBridgeInvites.add(room to inviteNetwork)
                    }
                    continue
                }
                if (membership != null && membership != Membership.JOINED) {
                    continue
                }
                joinedRooms.add(room)
            }
            refreshOwnBridgeGhostIds(joinedRooms, domain, _currentUserId.value)
            val summaries = mutableListOf<ChatRoomSummary>()
            for (room in joinedRooms) {
                runCatching { mapRoomSummary(room) }
                    .onFailure { err ->
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        Log.w("ConfluoMatrix", "mapRoomSummary failed for ${room.id()}", err)
                    }
                    .getOrNull()
                    ?.let { summaries.add(it) }
            }
            val bots = summaries.count { it.isBridgeBotRoom }
            val lowPrio = summaries.count { it.isLowPriority }
            Log.d("ConfluoMatrix", "scheduleRoomRefresh: snapshot=${snapshot.size}, mapped=${summaries.size}, bots=$bots, lowPrio=$lowPrio, bridgeInvites=${pendingBridgeInvites.size}")
            val sorted = summaries.sortedWith(
                compareByDescending<ChatRoomSummary> { it.isPinned }
                    .thenByDescending { it.lastTimestampMs },
            )
            _rooms.value = sorted
            hasCompletedInitialRoomRefresh = true
            roomCacheStore.saveRooms(sorted)
            scope.launch { InboxWidgetUpdater.update(context, sorted) }
            updateBridgeStatuses(sorted)
            runAutoMergeIfEnabled(sorted)
            if (pendingBridgeInvites.isNotEmpty()) {
                if (hasCompletedInitialRoomRefresh) {
                    val existingChatsByNet = _rooms.value
                        .filter { !it.isBridgeBotRoom && it.network != BridgeNetwork.MATRIX }
                        .map { it.network }
                        .toSet()
                    val connectedNets = _bridgeStatuses.value
                        .filter { it.isConnected && !it.isSyncing }
                        .map { it.network }
                        .toSet()
                    pendingBridgeInvites
                        .map { it.second }
                        .distinct()
                        .filter { it !in existingChatsByNet && it !in connectedNets }
                        .forEach { beginBridgeInitialSync(it) }
                }
                enqueueBridgeAutoJoins(pendingBridgeInvites)
            }
    }

    private suspend fun detectBridgeInviteNetwork(room: Room, homeserverDomain: String): BridgeNetwork? {
        val info = runCatching { room.roomInfo() }.getOrNull() ?: return null
        val inviterId = runCatching { room.inviter()?.userId }.getOrNull()
        val candidateIds = buildList {
            if (!inviterId.isNullOrBlank()) add(inviterId)
            info.serviceMembers.forEach { add(it) }
            info.heroes.forEach { add(it.userId) }
        }
        return candidateIds.firstNotNullOfOrNull {
            BridgeNetworkDetector.detectBridgeNetworkFromUserId(it, homeserverDomain)
        }
    }

    private fun cancelPendingAutoJoinsForNetwork(network: BridgeNetwork) {
        synchronized(attemptedAutoJoinRooms) {
            val matchingRoomIds = pendingAutoJoinNetworks
                .filterValues { it == network }
                .keys
                .toSet()
            if (matchingRoomIds.isEmpty()) return

            var removedFromQueue = 0
            val iter = pendingAutoJoinQueue.iterator()
            while (iter.hasNext()) {
                if (iter.next().id() in matchingRoomIds) {
                    iter.remove()
                    removedFromQueue++
                }
            }
            matchingRoomIds.forEach { roomId ->
                pendingAutoJoinNetworks.remove(roomId)
                attemptedAutoJoinRooms.remove(roomId)
            }
            if (pendingAutoJoinQueue.isEmpty()) {
                autoJoinTotalCount = 0
                autoJoinCompletedCount = 0
            } else {
                autoJoinTotalCount = (autoJoinTotalCount - removedFromQueue).coerceAtLeast(autoJoinCompletedCount)
            }
        }
    }

    private fun enqueueBridgeAutoJoins(rooms: List<Pair<Room, BridgeNetwork>>) {
        val shouldStart = synchronized(attemptedAutoJoinRooms) {
            if (autoJoinJob?.isActive != true && pendingAutoJoinQueue.isEmpty()) {
                autoJoinTotalCount = 0
                autoJoinCompletedCount = 0
            }
            var added = false
            for ((room, network) in rooms) {
                val id = room.id()
                if (attemptedAutoJoinRooms.add(id)) {
                    pendingAutoJoinQueue.addLast(room)
                    pendingAutoJoinNetworks[id] = network
                    autoJoinTotalCount++
                    added = true
                }
            }
            added && autoJoinJob?.isActive != true
        }
        refreshInitialSyncState()
        updateBridgeStatuses(_rooms.value)
        if (!shouldStart) return

        autoJoinJob = scope.launch {
            var joinedAny = false
            while (true) {
                val nextRoom = synchronized(attemptedAutoJoinRooms) {
                    if (pendingAutoJoinQueue.isEmpty()) null else pendingAutoJoinQueue.removeFirst()
                } ?: break

                val roomId = nextRoom.id()
                val roomNetwork = synchronized(attemptedAutoJoinRooms) { pendingAutoJoinNetworks[roomId] }
                if (roomNetwork != null && roomNetwork in disconnectedBridges.value) {
                    synchronized(attemptedAutoJoinRooms) {
                        attemptedAutoJoinRooms.remove(roomId)
                        pendingAutoJoinNetworks.remove(roomId)
                        autoJoinCompletedCount++
                    }
                    refreshInitialSyncState()
                    continue
                }
                var joined = false
                for (attempt in 1..3) {
                    val res = runCatching { nextRoom.join() }
                    if (res.isSuccess) {
                        if (roomNetwork != null && roomNetwork in disconnectedBridges.value) {
                            runCatching { leaveAndForgetRoom(nextRoom) }
                        } else {
                            if (roomNetwork != null && isInitialSyncAutoReadActive(roomNetwork)) {
                                runCatching { nextRoom.markAsRead(ReceiptType.READ) }
                            }
                            joined = true
                            joinedAny = true
                            Log.d("ConfluoMatrix", "Auto-joined bridge invite room=$roomId")
                        }
                        break
                    }
                    val msg = res.exceptionOrNull()?.message.orEmpty()
                    val isRateLimit = msg.contains("429") || msg.contains("M_LIMIT_EXCEEDED", ignoreCase = true)
                    if (!isRateLimit || attempt == 3) {
                        Log.w("ConfluoMatrix", "Auto-join failed for $roomId (attempt=$attempt): $msg")
                        break
                    }
                    delay(2000L * attempt)
                }
                synchronized(attemptedAutoJoinRooms) {
                    if (!joined) {
                        attemptedAutoJoinRooms.remove(roomId)
                    }
                    autoJoinCompletedCount++
                    pendingAutoJoinNetworks.remove(roomId)
                }
                refreshInitialSyncState()
                if (joined) {
                    delay(300L)
                }
            }
            synchronized(attemptedAutoJoinRooms) {
                if (pendingAutoJoinQueue.isEmpty()) {
                    autoJoinTotalCount = 0
                    autoJoinCompletedCount = 0
                    pendingAutoJoinNetworks.clear()
                }
            }
            refreshInitialSyncState()
            updateBridgeStatuses(_rooms.value)
            if (joinedAny) {
                scheduleRoomRefresh()
            }
        }
    }

    private suspend fun mapRoomSummary(room: Room): ChatRoomSummary {
        val info = room.roomInfo()
        val latest = room.latestEvent()
        val (lastText, lastTs) = extractLatestMessage(latest)
        val memberIds = buildList {
            info.serviceMembers.forEach { add(it) }
            info.heroes.forEach { add(it.userId) }
        }
        val rawDisplayName = info.displayName?.takeIf { it.isNotBlank() }
            ?: info.heroes.firstNotNullOfOrNull { hero ->
                hero.displayName?.takeIf { it.isNotBlank() && !ContactNameResolver.isMatrixId(it) }
            }
            ?: info.rawName?.takeIf { it.isNotBlank() }
            ?: info.id
        val displayName = contactNameResolver.resolveRoomDisplayName(rawDisplayName, memberIds)
        val network = BridgeNetworkDetector.detectNetwork(
            displayName = rawDisplayName,
            topic = info.topic,
            canonicalAlias = info.canonicalAlias,
            memberUserIds = memberIds,
        )
        val isBotRoom = BridgeNetworkDetector.isBridgeBotRoom(
            displayName = rawDisplayName,
            memberUserIds = memberIds,
            lastMessage = lastText,
            isDirect = info.isDirect || info.isDm,
            joinedMembersCount = info.joinedMembersCount.toInt(),
        )
        val myId = _currentUserId.value
        val currentOwnGhosts = synchronized(ownBridgeGhostIds) { ownBridgeGhostIds.toSet() }
        val isLatestFromMe = isLatestEventFromMe(latest, myId, currentOwnGhosts)
        val rawUnreadCount = info.numUnreadMessages.toInt()
        val suppressUnreadForInitialSync = network != BridgeNetwork.MATRIX &&
            !isBotRoom &&
            isInitialSyncAutoReadActive(network)
        val unreadCount = effectiveUnreadCount(rawUnreadCount, isLatestFromMe || suppressUnreadForInitialSync)
        if ((isLatestFromMe || suppressUnreadForInitialSync) && rawUnreadCount > 0 && lastTs > 0L) {
            markOwnLatestRoomAsRead(room, info.id, lastTs)
        }
        val cachedDmMembers = dmRoomNonBotMembersCache[info.id]?.second
        val isDirectRoom = info.isDirect || info.isDm || (
            network != BridgeNetwork.MATRIX &&
                !isBotRoom &&
                cachedDmMembers != null &&
                cachedDmMembers.size <= 2 &&
                cachedDmMembers.any { it in currentOwnGhosts }
            )
        val avatarUrl = info.avatarUrl?.takeIf { it.isNotBlank() }
            ?: if (isDirectRoom) {
                info.heroes.firstOrNull { !it.avatarUrl.isNullOrBlank() }?.avatarUrl
            } else {
                null
            }
        return ChatRoomSummary(
            id = info.id,
            displayName = displayName,
            lastMessage = lastText,
            lastTimestampMs = lastTs,
            unreadCount = unreadCount,
            isMarkedUnread = info.isMarkedUnread,
            isEncrypted = info.encryptionState.name == "ENCRYPTED",
            isDirect = isDirectRoom,
            isPinned = info.isFavourite,
            isLowPriority = info.isLowPriority,
            network = network,
            avatarUrl = avatarUrl,
            isBridgeBotRoom = isBotRoom,
            memberUserIds = memberIds,
            joinedMembersCount = info.joinedMembersCount.toInt(),
        )
    }

    private fun extractLatestMessage(latest: LatestEventValue): Pair<String, Long> {
        return when (latest) {
            is LatestEventValue.Remote -> {
                val ts = latest.timestamp.toLong()
                val text = when (val content = latest.content) {
                    is TimelineItemContent.MsgLike -> when (val kind = content.content.kind) {
                        is MsgLikeKind.Message -> kind.content.body
                        is MsgLikeKind.Redacted -> "Messaggio eliminato"
                        is MsgLikeKind.Sticker -> "Sticker"
                        is MsgLikeKind.Poll -> "Sondaggio: ${kind.question}"
                        else -> "Messaggio"
                    }
                    is TimelineItemContent.RoomMembership -> "Cambio membri"
                    is TimelineItemContent.ProfileChange -> "Profilo aggiornato"
                    is TimelineItemContent.CallInvite -> "Chiamata"
                    else -> ""
                }
                text to ts
            }
            is LatestEventValue.Local -> "Invio in corso..." to System.currentTimeMillis()
            else -> "" to 0L
        }
    }

    private fun isLatestEventFromMe(
        latest: LatestEventValue,
        currentUserId: String?,
        ownGhostIds: Set<String> = emptySet(),
    ): Boolean {
        return when (latest) {
            is LatestEventValue.Local -> true
            is LatestEventValue.Remote -> {
                latest.isOwn ||
                    (currentUserId != null && latest.sender == currentUserId) ||
                    latest.sender in ownGhostIds
            }
            else -> false
        }
    }

    private val syncedDmMemberRoomIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private suspend fun refreshOwnBridgeGhostIds(
        joinedRooms: List<Room>,
        homeserverDomain: String?,
        currentUserId: String?,
    ) {
        val domain = homeserverDomain.orEmpty()
        val dmGhostsByNetwork = mutableMapOf<BridgeNetwork, MutableList<Set<String>>>()
        var remoteMemberFetches = 0
        for (room in joinedRooms) {
            val joinedCount = runCatching { room.joinedMembersCount().toInt() }.getOrNull() ?: continue
            if (joinedCount !in 2..4) continue
            val roomId = room.id()
            val cached = dmRoomNonBotMembersCache[roomId]
            val nonBotMembers = if (cached != null && cached.first == joinedCount) {
                cached.second
            } else {
                val collected = mutableSetOf<String>()
                runCatching {
                    room.roomInfo().heroes.forEach { collected.add(it.userId) }
                }
                runCatching {
                    room.membersNoSync().use { iter ->
                        val chunk = iter.nextChunk(10u)
                        chunk?.forEach { m -> collected.add(m.userId) }
                    }
                }
                (runCatching { room.latestEvent() }.getOrNull() as? LatestEventValue.Remote)
                    ?.sender
                    ?.let { collected.add(it) }
                var fetchedFromServer = false
                if (collected.size < joinedCount &&
                    remoteMemberFetches < 6 &&
                    roomId !in syncedDmMemberRoomIds
                ) {
                    remoteMemberFetches++
                    syncedDmMemberRoomIds.add(roomId)
                    runCatching {
                        room.members().use { iter ->
                            val chunk = iter.nextChunk(10u)
                            chunk?.forEach { m -> collected.add(m.userId) }
                        }
                        fetchedFromServer = true
                    }
                }
                val filtered = collected.filterTo(mutableSetOf()) { uid ->
                    val localpart = uid.removePrefix("@").substringBefore(":").lowercase()
                    uid != currentUserId &&
                        !BridgeNetworkDetector.isBridgeBotUserId(uid, domain) &&
                        localpart != "subito_subito"
                }
                if (fetchedFromServer || collected.size >= joinedCount) {
                    dmRoomNonBotMembersCache[roomId] = joinedCount to filtered
                }
                filtered
            }
            if (nonBotMembers.size !in 1..2) continue
            val ghostsByNet = mutableMapOf<BridgeNetwork, MutableSet<String>>()
            for (uid in nonBotMembers) {
                val net = BridgeNetworkDetector.detectBridgeGhostNetwork(uid, domain) ?: continue
                ghostsByNet.getOrPut(net) { mutableSetOf() }.add(uid)
            }
            for ((net, ghosts) in ghostsByNet) {
                dmGhostsByNetwork.getOrPut(net) { mutableListOf() }.add(ghosts)
            }
        }
        val detected = findOwnBridgeGhostIds(dmGhostsByNetwork)
        if (detected.isNotEmpty()) {
            val added = synchronized(ownBridgeGhostIds) {
                ownBridgeGhostIds.addAll(detected)
            }
            if (added) {
                Log.d("ConfluoMatrix", "Detected own bridge ghosts: $detected")
            }
        }
    }

    private fun markOwnLatestRoomAsRead(room: Room, roomId: String, timestampMs: Long) {
        val previous = autoMarkedOwnReadTimestamps[roomId]
        if (previous != null && previous >= timestampMs) return
        autoMarkedOwnReadTimestamps[roomId] = timestampMs
        scope.launch {
            runCatching { room.markAsRead(ReceiptType.READ) }
                .onFailure {
                    autoMarkedOwnReadTimestamps.remove(roomId, timestampMs)
                    Log.w("ConfluoMatrix", "Auto markAsRead failed for own latest message in $roomId", it)
                }
        }
    }

    private val readyNetworks = setOf(
        BridgeNetwork.WHATSAPP,
        BridgeNetwork.INSTAGRAM,
        BridgeNetwork.MESSENGER,
        BridgeNetwork.TELEGRAM,
        BridgeNetwork.SIGNAL,
        BridgeNetwork.GOOGLE_MESSAGES,
        BridgeNetwork.DISCORD,
        BridgeNetwork.SLACK,
        BridgeNetwork.LINKEDIN,
        BridgeNetwork.SUBITO,
        BridgeNetwork.VINTED,
        BridgeNetwork.EBAY,
        BridgeNetwork.MUSE,
    )

    private fun updateBridgeStatuses(summaries: List<ChatRoomSummary>) {
        val activeAutoJoinNetworks = synchronized(attemptedAutoJoinRooms) {
            pendingAutoJoinNetworks.values.toSet()
        }
        val statuses = buildBridgeStatuses(
            summaries = summaries,
            domain = _homeserverDomain.value,
            readyNetworks = readyNetworks,
            disconnectedNetworks = disconnectedBridges.value,
            autoJoiningNetworks = activeAutoJoinNetworks,
        )
        _bridgeStatuses.value = statuses
        refreshInitialSyncState(statuses)
    }

    private fun refreshInitialSyncState(statuses: List<BridgeStatus> = _bridgeStatuses.value) {
        val status = _syncStatus.value
        val isMatrixSyncing = _isLoggedIn.value &&
            _rooms.value.isEmpty() && (
            status == SyncStatus.CONNECTING ||
                (status == SyncStatus.RUNNING && !hasCompletedInitialRoomRefresh)
            )
        val (total, completed, joinNetworks) = synchronized(attemptedAutoJoinRooms) {
            Triple(
                autoJoinTotalCount,
                autoJoinCompletedCount,
                pendingAutoJoinNetworks.values.distinct(),
            )
        }
        val waitingNetworks = if (_isLoggedIn.value && status != SyncStatus.DISCONNECTED) {
            statuses
                .filter { it.isConnected && it.isSyncing && it.network !in joinNetworks }
                .map { it.network }
        } else {
            emptyList()
        }
        _initialSyncState.value = InitialSyncState(
            isMatrixSyncing = isMatrixSyncing,
            autoJoinTotal = total,
            autoJoinCompleted = completed,
            autoJoinNetworks = joinNetworks,
            waitingNetworks = waitingNetworks,
        )
    }

    fun beginBridgeInitialSync(network: BridgeNetwork) {
        if (network == BridgeNetwork.MATRIX || network.category == BridgeCategory.AI) return
        initialSyncAutoReadDeadlines[network] = System.currentTimeMillis() + INITIAL_SYNC_AUTO_READ_WINDOW_MS
    }

    private fun isInitialSyncAutoReadActive(network: BridgeNetwork): Boolean {
        val deadline = initialSyncAutoReadDeadlines[network] ?: return false
        if (System.currentTimeMillis() <= deadline) return true
        initialSyncAutoReadDeadlines.remove(network, deadline)
        return false
    }

    suspend fun markBridgeDisconnected(network: BridgeNetwork, disconnected: Boolean) {
        disconnectedBridges.value = if (disconnected) {
            disconnectedBridges.value + network
        } else {
            hiddenLeavingRoomIds.clear()
            disconnectedBridges.value - network
        }
        if (disconnected) {
            initialSyncAutoReadDeadlines.remove(network)
            cancelPendingAutoJoinsForNetwork(network)
        } else {
            beginBridgeInitialSync(network)
        }
        sessionStore.setBridgeDisconnected(network.name, disconnected)
        updateBridgeStatuses(_rooms.value)
    }

    private suspend fun loadAndSyncMergedChats(c: Client) {
        val localPayload = sessionStore.loadMergedChatsJson()?.let { raw ->
            runCatching { mergeJson.decodeFromString<MergedChatsPayload>(raw) }.getOrNull()
        }
        if (localPayload != null) {
            _mergedPayload.value = localPayload
        }
        val remoteRaw = runCatching { c.accountData(MERGED_CHATS_ACCOUNT_DATA_TYPE) }.getOrNull()
        val remotePayload = remoteRaw?.let { raw ->
            runCatching { mergeJson.decodeFromString<MergedChatsPayload>(raw) }.getOrNull()
        }
        when {
            remotePayload != null && (localPayload == null || remotePayload.updatedAtMs >= localPayload.updatedAtMs) -> {
                _mergedPayload.value = remotePayload
                sessionStore.saveMergedChatsJson(mergeJson.encodeToString(MergedChatsPayload.serializer(), remotePayload))
            }
            localPayload != null && (remotePayload == null || localPayload.updatedAtMs > remotePayload.updatedAtMs) -> {
                runCatching {
                    c.setAccountData(
                        MERGED_CHATS_ACCOUNT_DATA_TYPE,
                        mergeJson.encodeToString(MergedChatsPayload.serializer(), localPayload),
                    )
                }
            }
        }
    }

    private suspend fun persistMergedPayload(updated: MergedChatsPayload) {
        _mergedPayload.value = updated
        val encoded = mergeJson.encodeToString(MergedChatsPayload.serializer(), updated)
        sessionStore.saveMergedChatsJson(encoded)
        val c = client ?: return
        scope.launch {
            runCatching { c.setAccountData(MERGED_CHATS_ACCOUNT_DATA_TYPE, encoded) }
                .onFailure { Log.w("ConfluoMatrix", "Failed to sync merged_chats account data", it) }
        }
    }

    suspend fun mergeRooms(
        roomIds: List<String>,
        customName: String = "",
        defaultRoomId: String? = null,
    ): MergedChatGroup? = withContext(Dispatchers.IO) {
        val distinctIds = roomIds.distinct().filter { it.isNotBlank() }
        if (distinctIds.size < 2) return@withContext null
        val now = System.currentTimeMillis()
        val current = _mergedPayload.value
        val remainingGroups = current.groups.mapNotNull { g ->
            val filtered = g.roomIds.filterNot { it in distinctIds }
            if (filtered.size >= 2) g.copy(roomIds = filtered) else null
        }
        val newGroup = MergedChatGroup(
            id = UUID.randomUUID().toString(),
            customName = customName.trim(),
            roomIds = distinctIds,
            defaultRoomId = defaultRoomId?.takeIf { it in distinctIds } ?: distinctIds.first(),
            updatedAtMs = now,
        )
        persistMergedPayload(
            current.copy(
                groups = remainingGroups + newGroup,
                updatedAtMs = now,
            ),
        )
        newGroup
    }

    suspend fun updateMergedGroup(
        groupId: String,
        customName: String,
        defaultRoomId: String?,
        roomIds: List<String>,
    ) = withContext(Dispatchers.IO) {
        val distinctIds = roomIds.distinct().filter { it.isNotBlank() }
        if (distinctIds.size < 2) {
            unmergeGroup(groupId)
            return@withContext
        }
        val now = System.currentTimeMillis()
        val current = _mergedPayload.value
        val updatedGroups = current.groups.map { g ->
            if (g.id == groupId) {
                g.copy(
                    customName = customName.trim(),
                    roomIds = distinctIds,
                    defaultRoomId = defaultRoomId?.takeIf { it in distinctIds } ?: distinctIds.first(),
                    updatedAtMs = now,
                )
            } else {
                g
            }
        }
        persistMergedPayload(current.copy(groups = updatedGroups, updatedAtMs = now))
    }

    suspend fun unmergeGroup(groupId: String) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val current = _mergedPayload.value
        val targetGroup = current.groups.firstOrNull { it.id == groupId } ?: return@withContext
        val updatedGroups = current.groups.filterNot { it.id == groupId }
        val roomsById = _rooms.value.associateBy { it.id }
        val memberRooms = targetGroup.roomIds.mapNotNull { roomsById[it] }
        val keysToExclude = buildList {
            targetGroup.autoMergeKey?.let { add(it) }
            addAll(extractAutoMergeKeysForRooms(memberRooms))
        }.distinct()
        val updatedExcluded = (current.excludedAutoMergeKeys + keysToExclude).distinct()
        persistMergedPayload(
            current.copy(
                groups = updatedGroups,
                excludedAutoMergeKeys = updatedExcluded,
                updatedAtMs = now,
            ),
        )
    }

    suspend fun setAutoMergeEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        val current = _mergedPayload.value
        if (current.autoMergeEnabled == enabled) return@withContext
        val now = System.currentTimeMillis()
        val updated = current.copy(autoMergeEnabled = enabled, updatedAtMs = now)
        persistMergedPayload(updated)
        if (enabled) {
            runAutoMergeIfEnabled(_rooms.value)
        }
    }

    private suspend fun runAutoMergeIfEnabled(rooms: List<ChatRoomSummary>) {
        val current = _mergedPayload.value
        val roomsById = rooms.associateBy { it.id }
        val cleanedGroups = current.groups.filterNot { isInvalidSingleWordHandleGroup(it, roomsById) }
        val basePayload = if (cleanedGroups.size != current.groups.size) {
            current.copy(groups = cleanedGroups, updatedAtMs = System.currentTimeMillis())
        } else {
            current
        }
        val next = applyAutoMerge(
            rooms = rooms,
            payload = basePayload,
            nowMs = System.currentTimeMillis(),
            deviceContacts = contactNameResolver.getDeviceContacts(),
        ) ?: if (basePayload !== current) basePayload else return
        val addedCount = next.groups.size - current.groups.size
        Log.d(
            "ConfluoMerge",
            "Auto-merge applied: totalGroups=${next.groups.size}, deltaGroups=$addedCount, eligibleRooms=${rooms.count { !it.isBridgeBotRoom && it.isDirect }}",
        )
        persistMergedPayload(next)
    }

    suspend fun dismissMergeSuggestion(key: String) = withContext(Dispatchers.IO) {
        val current = _mergedPayload.value
        if (key in current.dismissedSuggestionKeys) return@withContext
        val now = System.currentTimeMillis()
        persistMergedPayload(
            current.copy(
                dismissedSuggestionKeys = current.dismissedSuggestionKeys + key,
                updatedAtMs = now,
            ),
        )
    }

    private suspend fun leaveAndForgetRoom(room: Room) {
        val roomId = room.id()
        hiddenLeavingRoomIds.add(roomId)
        runCatching { room.leave() }
            .onFailure { err -> Log.w("ConfluoMatrix", "leave failed for $roomId", err) }
        runCatching { room.forget() }
            .onFailure { err -> Log.w("ConfluoMatrix", "forget failed for $roomId", err) }
    }

    suspend fun clearNetworkChats(
        network: BridgeNetwork,
        extraRoomIds: Set<String> = emptySet(),
    ): Int = withContext(Dispatchers.IO) {
        cancelPendingAutoJoinsForNetwork(network)
        val knownRoomIds = _rooms.value.map { it.id }.toSet()
        val matchingIds = _rooms.value
            .filter { room ->
                room.network == network &&
                    (network.category == BridgeCategory.AI || !room.isBridgeBotRoom)
            }
            .map { it.id }
            .toSet() + extraRoomIds

        val unmappedRoomsToLeave = synchronized(rawRooms) { rawRooms.toList() }
            .filter { room ->
                val id = room.id()
                id !in knownRoomIds &&
                    id !in matchingIds &&
                    runCatching { room.membership() }.getOrNull() == Membership.JOINED
            }
            .filter { room ->
                val summary = runCatching { mapRoomSummary(room) }.getOrNull() ?: return@filter false
                summary.network == network && (network.category == BridgeCategory.AI || !summary.isBridgeBotRoom)
            }

        val allIdsToHide = matchingIds + unmappedRoomsToLeave.map { it.id() }
        if (allIdsToHide.isEmpty()) {
            updateBridgeStatuses(_rooms.value)
            return@withContext 0
        }

        hiddenLeavingRoomIds.addAll(allIdsToHide)
        val remaining = _rooms.value.filterNot { it.id in allIdsToHide }
        _rooms.value = remaining
        updateBridgeStatuses(remaining)

        val roomsToLeave = (matchingIds.mapNotNull { getRoom(it) } + unmappedRoomsToLeave)
            .distinctBy { it.id() }
        val semaphore = Semaphore(4)
        coroutineScope {
            roomsToLeave.map { room ->
                async {
                    semaphore.withPermit {
                        leaveAndForgetRoom(room)
                    }
                }
            }.awaitAll()
        }
        scheduleRoomRefresh()
        roomsToLeave.size
    }

    suspend fun leaveRoom(roomId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val room = getRoom(roomId)
            ?: return@withContext Result.failure(IllegalStateException("Stanza non trovata"))
        runCatching {
            leaveAndForgetRoom(room)
            val remaining = _rooms.value.filterNot { it.id == roomId }
            _rooms.value = remaining
            updateBridgeStatuses(remaining)
            scheduleRoomRefresh()
        }
    }

    fun getRoom(roomId: String): Room? {
        synchronized(rawRooms) {
            rawRooms.firstOrNull { it.id() == roomId }?.let { return it }
        }
        return runCatching { roomListService?.room(roomId) }.getOrNull()
    }

    suspend fun setRoomPinned(roomId: String, pinned: Boolean) = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext
        runCatching {
            room.setIsFavourite(pinned, null)
            scheduleRoomRefresh()
        }
    }

    suspend fun setRoomArchived(roomId: String, archived: Boolean) = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext
        runCatching {
            room.setIsLowPriority(archived, null)
            scheduleRoomRefresh()
        }
    }

    suspend fun setRoomUnread(roomId: String, unread: Boolean) = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext
        runCatching {
            room.setUnreadFlag(unread)
            if (!unread) {
                room.markAsRead(ReceiptType.READ)
            }
            scheduleRoomRefresh()
        }
    }

    suspend fun sendTyping(roomId: String, typing: Boolean) = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext
        runCatching { room.typingNotice(typing) }
    }

    suspend fun searchUsers(query: String): List<UserSearchHit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext emptyList()
        if (query.isBlank()) return@withContext emptyList()
        runCatching {
            val res = c.searchUsers(query.trim(), 20u)
            res.results.map {
                UserSearchHit(
                    userId = it.userId,
                    displayName = it.displayName,
                    avatarUrl = it.avatarUrl,
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun openOrCreateDirectRoom(
        targetUserId: String,
        roomName: String? = null,
        encrypted: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        val cleanId = targetUserId.trim()
        findExistingDirectRoomId(c, cleanId)?.let { return@withContext Result.success(it) }

        runCatching {
            val params = CreateRoomParameters(
                name = roomName,
                topic = null,
                isEncrypted = encrypted,
                isDirect = true,
                visibility = RoomVisibility.Private,
                preset = RoomPreset.TRUSTED_PRIVATE_CHAT,
                invite = listOf(cleanId),
                avatar = null,
                powerLevelContentOverride = null,
                joinRuleOverride = null,
                historyVisibilityOverride = null,
                canonicalAlias = null,
                isSpace = false,
            )
            val newRoomId = c.createRoom(params)
            runCatching { c.awaitRoomRemoteEcho(newRoomId) }
            scheduleRoomRefresh()
            newRoomId
        }
    }

    private suspend fun findExistingDirectRoomId(c: Client, targetUserId: String): String? {
        if (targetUserId.isEmpty()) return null
        val matchingSummaries = _rooms.value.filter { summary ->
            summary.isDirect &&
                summary.joinedMembersCount >= 2 && (
                    summary.memberUserIds.any { it.equals(targetUserId, ignoreCase = true) } ||
                        summary.displayName.equals(targetUserId, ignoreCase = true) ||
                        summary.id == targetUserId
                    )
        }
        if (matchingSummaries.isNotEmpty()) {
            val preferred = matchingSummaries.firstOrNull {
                val msg = it.lastMessage.trim().lowercase()
                !msg.contains("not your management room") && msg != "login" && msg != "login instagram"
            } ?: return null
            return preferred.id
        }

        runCatching {
            c.getDmRoom(targetUserId)?.use { dmRoom ->
                val info = dmRoom.roomInfo()
                if (info.joinedMembersCount >= 2u) info.id else null
            }
        }.getOrNull()?.let { return it }

        val snapshot = synchronized(rawRooms) { rawRooms.toList() }
        for (room in snapshot) {
            val info = runCatching { room.roomInfo() }.getOrNull() ?: continue
            if ((!info.isDirect && !info.isDm) || info.joinedMembersCount < 2u) continue
            val matches = info.heroes.any { it.userId.equals(targetUserId, ignoreCase = true) } ||
                info.serviceMembers.any { it.equals(targetUserId, ignoreCase = true) }
            if (matches) return info.id
        }
        return null
    }

    suspend fun createGroupRoom(
        name: String,
        inviteUserIds: List<String>,
        encrypted: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        runCatching {
            val params = CreateRoomParameters(
                name = name.trim(),
                topic = null,
                isEncrypted = encrypted,
                isDirect = false,
                visibility = RoomVisibility.Private,
                preset = RoomPreset.PRIVATE_CHAT,
                invite = inviteUserIds.map { it.trim() }.filter { it.isNotEmpty() },
                avatar = null,
                powerLevelContentOverride = null,
                joinRuleOverride = null,
                historyVisibilityOverride = null,
                canonicalAlias = null,
                isSpace = false,
            )
            val newRoomId = c.createRoom(params)
            runCatching { c.awaitRoomRemoteEcho(newRoomId) }
            scheduleRoomRefresh()
            newRoomId
        }
    }

    private val avatarMemoryCache = android.util.LruCache<String, ByteArray>(200)

    suspend fun loadMediaBytes(source: MediaSource): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { client?.getMediaContent(source) }.getOrNull()
    }

    suspend fun loadAvatarBytes(avatarUrl: String?, sizePx: Int = 128): ByteArray? {
        val url = avatarUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        avatarMemoryCache.get(url)?.let { return it }
        if (!url.startsWith("mxc://")) return null
        return withContext(Dispatchers.IO) {
            val c = client ?: return@withContext null
            val source = runCatching { MediaSource.fromUrl(url) }.getOrNull() ?: return@withContext null
            val bytes = runCatching {
                c.getCachedMediaThumbnail(source, sizePx.toULong(), sizePx.toULong(), false)
            }.getOrNull()
                ?: runCatching {
                    c.getMediaThumbnail(source, sizePx.toULong(), sizePx.toULong(), false)
                }.getOrNull()
                ?: runCatching {
                    c.getCachedMediaContent(source)
                }.getOrNull()
                ?: runCatching {
                    c.getMediaContent(source)
                }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                avatarMemoryCache.put(url, bytes)
            }
            bytes
        }
    }

    suspend fun openTimeline(
        roomId: String,
        network: BridgeNetwork? = null,
        onMessagesUpdated: (List<ChatMessage>) -> Unit,
    ): TimelineSession? = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext null
        val resolvedNetwork = network ?: _rooms.value.firstOrNull { it.id == roomId }?.network
        val timeline = room.timeline()
        val items = mutableListOf<TimelineItem>()
        val handle = timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                synchronized(items) {
                    applyTimelineDiff(items, diff)
                    val mapped = items.mapNotNull { mapTimelineItem(it, roomId, resolvedNetwork) }
                    onMessagesUpdated(mapped)
                }
            }
        })
        runCatching {
            timeline.markAsRead(ReceiptType.READ)
            room.setUnreadFlag(false)
        }
        TimelineSession(room = room, timeline = timeline, handle = handle)
    }

    private fun applyTimelineDiff(items: MutableList<TimelineItem>, diffs: List<TimelineDiff>) {
        for (diff in diffs) {
            when (diff) {
                is TimelineDiff.Reset -> {
                    items.clear()
                    items.addAll(diff.values)
                }
                is TimelineDiff.Append -> items.addAll(diff.values)
                is TimelineDiff.PushBack -> items.add(diff.value)
                is TimelineDiff.PushFront -> items.add(0, diff.value)
                is TimelineDiff.Insert -> {
                    val idx = diff.index.toInt().coerceIn(0, items.size)
                    items.add(idx, diff.value)
                }
                is TimelineDiff.Set -> {
                    val idx = diff.index.toInt()
                    if (idx in items.indices) items[idx] = diff.value
                }
                is TimelineDiff.Remove -> {
                    val idx = diff.index.toInt()
                    if (idx in items.indices) items.removeAt(idx)
                }
                is TimelineDiff.PopBack -> if (items.isNotEmpty()) items.removeAt(items.lastIndex)
                is TimelineDiff.PopFront -> if (items.isNotEmpty()) items.removeAt(0)
                is TimelineDiff.Truncate -> {
                    val len = diff.length.toInt()
                    while (items.size > len) items.removeAt(items.lastIndex)
                }
                is TimelineDiff.Clear -> items.clear()
            }
        }
    }

    private fun mapTimelineItem(
        item: TimelineItem,
        roomId: String,
        network: BridgeNetwork?,
    ): ChatMessage? {
        val event: EventTimelineItem = item.asEvent() ?: return null
        val uniqueId = "$roomId:${item.uniqueId()}"
        val eventId = when (val id = event.eventOrTransactionId) {
            is EventOrTransactionId.EventId -> id.eventId
            is EventOrTransactionId.TransactionId -> null
        }
        val rawSenderName = when (val p = event.senderProfile) {
            is ProfileDetails.Ready -> p.displayName ?: event.sender
            else -> event.sender
        }
        val isOwnMessage = event.isOwn || synchronized(ownBridgeGhostIds) { event.sender in ownBridgeGhostIds }
        val senderAvatarUrl = (event.senderProfile as? ProfileDetails.Ready)?.avatarUrl
        val senderName = contactNameResolver.resolveSenderDisplayName(
            rawSenderName = rawSenderName,
            senderUserId = event.sender,
            isOwn = isOwnMessage,
        )
        val sendStatus = when (event.localSendState) {
            is EventSendState.NotSentYet -> SendStatus.SENDING
            is EventSendState.SendingFailed -> SendStatus.FAILED
            else -> SendStatus.SENT
        }
        val myId = _currentUserId.value
        val reactions = event.reactions.map { r ->
            ReactionCount(
                emoji = r.key,
                count = r.senders.size,
                reactedByMe = myId != null && r.senders.any { it.senderId == myId },
            )
        }

        val content = event.content
        if (content !is TimelineItemContent.MsgLike) {
            val sysText = when (content) {
                is TimelineItemContent.CallInvite -> "Chiamata"
                else -> return null
            }
            return ChatMessage(
                id = uniqueId,
                eventId = eventId,
                senderId = event.sender,
                senderName = senderName,
                isOwn = isOwnMessage,
                timestampMs = event.timestamp.toLong(),
                body = sysText,
                kind = MessageKind.NOTICE,
                sendStatus = sendStatus,
            )
        }

        val msgLike = content.content
        val (replySender, replyBody) = extractReplyInfo(msgLike.inReplyTo)

        return when (val kind = msgLike.kind) {
            is MsgLikeKind.Message -> {
                val mc = kind.content
                var msgKind = MessageKind.TEXT
                var mediaSource: MediaSource? = null
                var filename: String? = null
                var mimeType: String? = null

                when (val mt = mc.msgType) {
                    is MessageType.Text -> msgKind = MessageKind.TEXT
                    is MessageType.Notice -> msgKind = MessageKind.NOTICE
                    is MessageType.Image -> {
                        msgKind = MessageKind.IMAGE
                        mediaSource = mt.content.source
                        filename = mt.content.filename
                        mimeType = mt.content.info?.mimetype
                    }
                    is MessageType.Audio -> {
                        msgKind = MessageKind.AUDIO
                        mediaSource = mt.content.source
                        filename = mt.content.filename
                        mimeType = mt.content.info?.mimetype
                    }
                    is MessageType.Video -> {
                        msgKind = MessageKind.VIDEO
                        mediaSource = mt.content.source
                        filename = mt.content.filename
                        mimeType = mt.content.info?.mimetype
                    }
                    is MessageType.File -> {
                        msgKind = MessageKind.FILE
                        mediaSource = mt.content.source
                        filename = mt.content.filename
                        mimeType = mt.content.info?.mimetype
                    }
                    else -> msgKind = MessageKind.OTHER
                }

                ChatMessage(
                    id = uniqueId,
                    eventId = eventId,
                    senderId = event.sender,
                    senderName = senderName,
                    senderAvatarUrl = senderAvatarUrl,
                    isOwn = isOwnMessage,
                    timestampMs = event.timestamp.toLong(),
                    body = mc.body,
                    kind = msgKind,
                    mediaSource = mediaSource,
                    mimeType = mimeType,
                    filename = filename,
                    replyToBody = replyBody,
                    replyToSender = replySender,
                    reactions = reactions,
                    sendStatus = sendStatus,
                    isEdited = mc.isEdited,
                    roomId = roomId,
                    network = network,
                )
            }
            is MsgLikeKind.Redacted -> ChatMessage(
                id = uniqueId,
                eventId = eventId,
                senderId = event.sender,
                senderName = senderName,
                isOwn = isOwnMessage,
                timestampMs = event.timestamp.toLong(),
                body = "Messaggio eliminato",
                kind = MessageKind.REDACTED,
                sendStatus = sendStatus,
                roomId = roomId,
                network = network,
            )
            else -> null
        }
    }

    private fun extractReplyInfo(inReplyTo: InReplyToDetails?): Pair<String?, String?> {
        if (inReplyTo == null) return null to null
        val details = runCatching { inReplyTo.event() }.getOrNull()
        if (details is EmbeddedEventDetails.Ready) {
            val rawSender = when (val p = details.senderProfile) {
                is ProfileDetails.Ready -> p.displayName ?: details.sender
                else -> details.sender
            }
            val myId = _currentUserId.value
            val isOwnReply = (myId != null && details.sender == myId) ||
                synchronized(ownBridgeGhostIds) { details.sender in ownBridgeGhostIds }
            val sender = contactNameResolver.resolveSenderDisplayName(
                rawSenderName = rawSender,
                senderUserId = details.sender,
                isOwn = isOwnReply,
            )
            val body = when (val c = details.content) {
                is TimelineItemContent.MsgLike -> when (val k = c.content.kind) {
                    is MsgLikeKind.Message -> k.content.body
                    is MsgLikeKind.Redacted -> "Messaggio eliminato"
                    else -> "Messaggio"
                }
                else -> "Messaggio"
            }
            return sender to body
        }
        return null to "In risposta a un messaggio"
    }

    suspend fun sendText(timeline: Timeline, text: String, replyToEventId: String?) {
        withContext(Dispatchers.IO) {
            val content = messageEventContentFromMarkdown(text)
            if (replyToEventId != null) {
                timeline.sendReply(content, replyToEventId)
            } else {
                timeline.send(content)
            }
        }
    }

    suspend fun sendTextToRoom(roomId: String, text: String, replyToEventId: String? = null): Boolean =
        withContext(Dispatchers.IO) {
            val room = getRoom(roomId) ?: return@withContext false
            runCatching {
                val timeline = room.timeline()
                try {
                    sendText(timeline, text, replyToEventId)
                    true
                } finally {
                    timeline.close()
                }
            }.getOrDefault(false)
        }

    suspend fun editMessage(roomId: String, eventId: String, newText: String) {
        withContext(Dispatchers.IO) {
            val room = getRoom(roomId) ?: return@withContext
            val content = messageEventContentFromMarkdown(newText)
            runCatching { room.edit(eventId, content) }
        }
    }

    suspend fun redactMessage(timeline: Timeline, eventId: String) {
        withContext(Dispatchers.IO) {
            syncRetryJob?.cancel()
            syncRetryJob = null
            syncRetryCount = 0
            runCatching {
                timeline.redactEvent(EventOrTransactionId.EventId(eventId), null)
            }
        }
    }

    suspend fun toggleReaction(timeline: Timeline, eventId: String, emoji: String) {
        withContext(Dispatchers.IO) {
            syncRetryJob?.cancel()
            syncRetryJob = null
            syncRetryCount = 0
            runCatching {
                timeline.toggleReaction(EventOrTransactionId.EventId(eventId), emoji)
            }
        }
    }

    suspend fun sendImageFile(timeline: Timeline, file: File, mimeType: String?) {
        withContext(Dispatchers.IO) {
            val params = UploadParameters(
                source = UploadSource.File(file.absolutePath),
                caption = null,
                formattedCaption = null,
                mentions = null,
                inReplyTo = null,
                extraContentJson = null,
            )
            val imageInfo = ImageInfo(
                height = null,
                width = null,
                mimetype = mimeType,
                size = file.length().toULong(),
                thumbnailInfo = null,
                thumbnailSource = null,
                blurhash = null,
                isAnimated = null,
            )
            timeline.sendAttachment(params, AttachmentKind.Image(imageInfo = imageInfo, thumbnailSource = null))
        }
    }

    suspend fun sendGenericFile(timeline: Timeline, file: File, mimeType: String?) {
        withContext(Dispatchers.IO) {
            val params = UploadParameters(
                source = UploadSource.File(file.absolutePath),
                caption = null,
                formattedCaption = null,
                mentions = null,
                inReplyTo = null,
                extraContentJson = null,
            )
            val fileInfo = FileInfo(
                mimetype = mimeType,
                size = file.length().toULong(),
                thumbnailInfo = null,
                thumbnailSource = null,
            )
            timeline.sendAttachment(params, AttachmentKind.File(fileInfo = fileInfo))
        }
    }

    suspend fun sendAudioFile(
        timeline: Timeline,
        file: File,
        mimeType: String?,
        durationMs: Long,
    ) {
        withContext(Dispatchers.IO) {
            val params = UploadParameters(
                source = UploadSource.File(file.absolutePath),
                caption = null,
                formattedCaption = null,
                mentions = null,
                inReplyTo = null,
                extraContentJson = null,
            )
            val audioInfo = AudioInfo(
                duration = Duration.ofMillis(durationMs.coerceAtLeast(500L)),
                size = file.length().toULong(),
                mimetype = mimeType ?: "audio/mp4",
            )
            timeline.sendAttachment(params, AttachmentKind.Audio(audioInfo = audioInfo))
        }
    }
}

class TimelineSession(
    val room: Room,
    val timeline: Timeline,
    private val handle: TaskHandle,
) {
    fun close() {
        handle.cancel()
        timeline.close()
    }
}

/**
 * Calcola lo stato dei bridge a partire dalle stanze sincronizzate.
 */
internal fun buildBridgeStatuses(
    summaries: List<ChatRoomSummary>,
    domain: String,
    readyNetworks: Set<BridgeNetwork>,
    disconnectedNetworks: Set<BridgeNetwork> = emptySet(),
    autoJoiningNetworks: Set<BridgeNetwork> = emptySet(),
): List<BridgeStatus> {
    val botRooms = summaries.filter { it.isBridgeBotRoom || it.network.category == BridgeCategory.AI }
    return BridgeNetwork.entries
        .filter { it != BridgeNetwork.MATRIX }
        .map { net ->
            val matchingBots = botRooms
                .filter { bot ->
                    bot.network == net &&
                        (net.category == BridgeCategory.AI || bot.joinedMembersCount >= 2)
                }
                .sortedByDescending { it.lastTimestampMs }
            val matchingBot = matchingBots.firstOrNull { bot ->
                val msg = bot.lastMessage.trim().lowercase()
                !msg.contains("not your management room") && msg != "login" && msg != "login instagram"
            }
            val hasBotConfirmedLogin = matchingBots.any { bot ->
                val msg = bot.lastMessage.lowercase()
                msg.contains("successfully logged in") || msg.contains("logged in as")
            }
            val hasBotConfirmedLogout = matchingBots.any { bot ->
                val msg = bot.lastMessage.lowercase()
                msg.contains("successfully logged out") ||
                    msg.contains("you have been logged out") ||
                    msg.contains("logout successful") ||
                    msg.contains("not logged in") ||
                    msg.contains("no logins") ||
                    msg.contains("no active logins") ||
                    msg.contains("logged out") ||
                    msg.contains("scollegata") ||
                    msg.contains("scollegato")
            }
            val hasBridgedChats = summaries.any { !it.isBridgeBotRoom && it.network == net }
            val isExplicitlyDisconnected = hasBotConfirmedLogout || net in disconnectedNetworks
            val isLinked = if (net.category == BridgeCategory.AI) {
                matchingBot != null
            } else {
                !isExplicitlyDisconnected && (hasBridgedChats || hasBotConfirmedLogin)
            }
            val isPresent = matchingBot != null || hasBridgedChats
            val isWip = !isPresent && net !in readyNetworks
            val isAutoJoining = net in autoJoiningNetworks
            val isBridgeSyncing = isLinked && net.category != BridgeCategory.AI && (isAutoJoining || (hasBotConfirmedLogin && !hasBridgedChats))
            val defaultBotName = net.botLocalpartPrefixes.firstOrNull() ?: "${net.name.lowercase()}bot"
            BridgeStatus(
                network = net,
                botUserId = "@$defaultBotName:$domain",
                roomId = matchingBot?.id,
                isConnected = isLinked,
                isWorkInProgress = isWip,
                isSyncing = isBridgeSyncing,
                summary = when {
                    isExplicitlyDisconnected && matchingBot != null -> "Scollegato • tocca Collega"
                    isExplicitlyDisconnected -> "Scollegato • pronto per il pairing"
                    isAutoJoining -> "Sincronizzazione chat in corso..."
                    hasBridgedChats -> "Attivo • chat sincronizzate"
                    hasBotConfirmedLogin -> "Collegato • sincronizzazione iniziale..."
                    matchingBot != null && net.category == BridgeCategory.AI -> "Assistente pronto"
                    matchingBot != null -> "Non collegato • tocca Collega"
                    isWip -> "Work in progress"
                    else -> "Non collegato • pronto per il pairing"
                },
            )
        }
}

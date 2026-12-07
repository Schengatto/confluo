package it.farnararo.confluo.data

import android.content.Context
import it.farnararo.confluo.model.BridgeCategory
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.BridgeNetworkDetector
import it.farnararo.confluo.model.BridgeStatus
import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.MessageKind
import it.farnararo.confluo.model.ReactionCount
import it.farnararo.confluo.model.SendStatus
import it.farnararo.confluo.model.SyncStatus
import it.farnararo.confluo.model.UserSearchHit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.PushFormat
import org.matrix.rustcomponents.sdk.PusherIdentifiers
import org.matrix.rustcomponents.sdk.PusherKind
import org.matrix.rustcomponents.sdk.ReceiptType
import org.matrix.rustcomponents.sdk.RecoveryState
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomListDynamicEntriesController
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

class MatrixClientManager(
    private val context: Context,
    private val sessionStore: SessionStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clientMutex = Mutex()

    private var client: Client? = null
    private var syncService: SyncService? = null
    private var roomListService: RoomListService? = null
    private var roomListController: RoomListDynamicEntriesController? = null
    private var syncStateHandle: TaskHandle? = null
    private var roomEntriesHandle: TaskHandle? = null

    private val rawRooms = mutableListOf<Room>()
    private var refreshJob: Job? = null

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

    private val _recoveryState = MutableStateFlow("UNKNOWN")
    val recoveryState: StateFlow<String> = _recoveryState.asStateFlow()

    private val _verificationState = MutableStateFlow("UNKNOWN")
    val verificationState: StateFlow<String> = _verificationState.asStateFlow()

    suspend fun tryRestoreSession(): Boolean = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            val saved = sessionStore.loadSession() ?: return@withContext false
            try {
                val builtClient = buildClient(saved.homeserverUrl, discover = false)
                builtClient.restoreSession(saved)
                attachClient(builtClient)
                true
            } catch (_: Exception) {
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
            runCatching {
                val server = homeserverUrl.trim().removeSuffix("/")
                require(server.isNotEmpty()) { "Inserisci il server Matrix" }
                val builtClient = buildClient(server)
                builtClient.login(
                    username = username.trim(),
                    password = password,
                    initialDeviceName = "Confluo Android",
                    deviceId = null,
                )
                sessionStore.saveSession(builtClient.session())
                attachClient(builtClient)
            }
        }
    }

    suspend fun logout() = clientMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                syncStateHandle?.cancel()
                roomEntriesHandle?.cancel()
                syncService?.stop()
                client?.logout()
            }
            syncStateHandle = null
            roomEntriesHandle = null
            roomListController = null
            roomListService = null
            syncService = null
            client = null
            rawRooms.clear()
            _rooms.value = emptyList()
            _bridgeStatuses.value = emptyList()
            _currentUserId.value = null
            _syncStatus.value = SyncStatus.DISCONNECTED
            _isLoggedIn.value = false
            _recoveryState.value = "UNKNOWN"
            _verificationState.value = "UNKNOWN"
            sessionStore.clearSession()
            File(context.filesDir, "matrix_data").deleteRecursively()
            File(context.cacheDir, "matrix_cache").deleteRecursively()
        }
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

        refreshEncryptionStatus(builtClient)
        updateBridgeStatuses(emptyList())

        val sync = builtClient.syncService().finish()
        syncService = sync

        syncStateHandle = sync.state(object : SyncServiceStateObserver {
            override fun onUpdate(state: SyncServiceState) {
                _syncStatus.value = when (state) {
                    SyncServiceState.IDLE -> SyncStatus.CONNECTING
                    SyncServiceState.RUNNING -> SyncStatus.RUNNING
                    SyncServiceState.TERMINATED -> SyncStatus.DISCONNECTED
                    SyncServiceState.ERROR -> SyncStatus.ERROR
                    SyncServiceState.OFFLINE -> SyncStatus.OFFLINE
                }
            }
        })

        val rls = sync.roomListService()
        roomListService = rls
        val allRoomsList = rls.allRooms()

        val result = allRoomsList.entriesWithDynamicAdapters(
            pageSize = 80u,
            listener = object : RoomListEntriesListener {
                override fun onUpdate(roomEntriesUpdate: List<RoomListEntriesUpdate>) {
                    applyRoomListUpdates(roomEntriesUpdate)
                }
            },
        )
        roomListController = result.controller()
        roomEntriesHandle = result.entriesStream()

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
            for (update in updates) {
                when (update) {
                    is RoomListEntriesUpdate.Reset -> {
                        rawRooms.clear()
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
        scheduleRoomRefresh()
    }

    private fun scheduleRoomRefresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val snapshot = synchronized(rawRooms) { rawRooms.toList() }
            val summaries = mutableListOf<ChatRoomSummary>()
            for (room in snapshot) {
                runCatching { mapRoomSummary(room) }.getOrNull()?.let { summaries.add(it) }
            }
            val sorted = summaries.sortedWith(
                compareByDescending<ChatRoomSummary> { it.isPinned }
                    .thenByDescending { it.lastTimestampMs },
            )
            _rooms.value = sorted
            updateBridgeStatuses(sorted)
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
        val displayName = info.displayName ?: info.rawName ?: info.id
        val network = BridgeNetworkDetector.detectNetwork(
            displayName = displayName,
            topic = info.topic,
            canonicalAlias = info.canonicalAlias,
            memberUserIds = memberIds,
        )
        val isBotRoom = BridgeNetworkDetector.isBridgeBotRoom(
            displayName = displayName,
            memberUserIds = memberIds,
        )
        return ChatRoomSummary(
            id = info.id,
            displayName = displayName,
            lastMessage = lastText,
            lastTimestampMs = lastTs,
            unreadCount = info.numUnreadMessages.toInt(),
            isMarkedUnread = info.isMarkedUnread,
            isEncrypted = info.encryptionState.name == "ENCRYPTED",
            isDirect = info.isDirect || info.isDm,
            isPinned = info.isFavourite,
            isLowPriority = info.isLowPriority,
            network = network,
            avatarUrl = info.avatarUrl,
            isBridgeBotRoom = isBotRoom,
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
        BridgeNetwork.MUSE,
    )

    private fun updateBridgeStatuses(summaries: List<ChatRoomSummary>) {
        val domain = _homeserverDomain.value
        val botRooms = summaries.filter { it.isBridgeBotRoom || it.network.category == BridgeCategory.AI }
        val statuses = BridgeNetwork.entries
            .filter { it != BridgeNetwork.MATRIX }
            .map { net ->
                val matchingBot = botRooms.firstOrNull { it.network == net }
                val hasBridgedChats = summaries.any { !it.isBridgeBotRoom && it.network == net }
                val isPresent = matchingBot != null || hasBridgedChats
                val isWip = !isPresent && net !in readyNetworks
                val botName = net.botLocalpartPrefixes.firstOrNull() ?: "${net.name.lowercase()}bot"
                BridgeStatus(
                    network = net,
                    botUserId = "@$botName:$domain",
                    roomId = matchingBot?.id,
                    isConnected = isPresent,
                    isWorkInProgress = isWip,
                    summary = when {
                        hasBridgedChats -> "Attivo • chat sincronizzate"
                        matchingBot != null -> "Bot pronto • tocca per configurare"
                        isWip -> "Work in progress"
                        else -> "Pronto per il collegamento"
                    },
                )
            }
        _bridgeStatuses.value = statuses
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
    ): Result<String> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("Non connesso"))
        val cleanId = targetUserId.trim()
        val existing = _rooms.value.firstOrNull { summary ->
            summary.isDirect && (
                summary.displayName.equals(cleanId, ignoreCase = true) ||
                    summary.id == cleanId
                )
        }
        if (existing != null) return@withContext Result.success(existing.id)

        runCatching {
            val params = CreateRoomParameters(
                name = roomName,
                topic = null,
                isEncrypted = false,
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

    suspend fun loadMediaBytes(source: MediaSource): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { client?.getMediaContent(source) }.getOrNull()
    }

    suspend fun openTimeline(
        roomId: String,
        onMessagesUpdated: (List<ChatMessage>) -> Unit,
    ): TimelineSession? = withContext(Dispatchers.IO) {
        val room = getRoom(roomId) ?: return@withContext null
        val timeline = room.timeline()
        val items = mutableListOf<TimelineItem>()
        val handle = timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                synchronized(items) {
                    applyTimelineDiff(items, diff)
                    val mapped = items.mapNotNull { mapTimelineItem(it) }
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

    private fun mapTimelineItem(item: TimelineItem): ChatMessage? {
        val event: EventTimelineItem = item.asEvent() ?: return null
        val uniqueId = item.uniqueId().toString()
        val eventId = when (val id = event.eventOrTransactionId) {
            is EventOrTransactionId.EventId -> id.eventId
            is EventOrTransactionId.TransactionId -> null
        }
        val senderName = when (val p = event.senderProfile) {
            is ProfileDetails.Ready -> p.displayName ?: event.sender
            else -> event.sender
        }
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
                is TimelineItemContent.RoomMembership -> "$senderName ha aggiornato i membri"
                is TimelineItemContent.ProfileChange -> "$senderName ha aggiornato il profilo"
                is TimelineItemContent.CallInvite -> "Chiamata"
                else -> return null
            }
            return ChatMessage(
                id = uniqueId,
                eventId = eventId,
                senderId = event.sender,
                senderName = senderName,
                isOwn = event.isOwn,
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
                    isOwn = event.isOwn,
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
                )
            }
            is MsgLikeKind.Redacted -> ChatMessage(
                id = uniqueId,
                eventId = eventId,
                senderId = event.sender,
                senderName = senderName,
                isOwn = event.isOwn,
                timestampMs = event.timestamp.toLong(),
                body = "Messaggio eliminato",
                kind = MessageKind.REDACTED,
                sendStatus = sendStatus,
            )
            else -> null
        }
    }

    private fun extractReplyInfo(inReplyTo: InReplyToDetails?): Pair<String?, String?> {
        if (inReplyTo == null) return null to null
        val details = runCatching { inReplyTo.event() }.getOrNull()
        if (details is EmbeddedEventDetails.Ready) {
            val sender = when (val p = details.senderProfile) {
                is ProfileDetails.Ready -> p.displayName ?: details.sender
                else -> details.sender
            }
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

    suspend fun editMessage(roomId: String, eventId: String, newText: String) {
        withContext(Dispatchers.IO) {
            val room = getRoom(roomId) ?: return@withContext
            val content = messageEventContentFromMarkdown(newText)
            runCatching { room.edit(eventId, content) }
        }
    }

    suspend fun redactMessage(timeline: Timeline, eventId: String) {
        withContext(Dispatchers.IO) {
            runCatching {
                timeline.redactEvent(EventOrTransactionId.EventId(eventId), null)
            }
        }
    }

    suspend fun toggleReaction(timeline: Timeline, eventId: String, emoji: String) {
        withContext(Dispatchers.IO) {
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

package it.farnararo.confluo.model

import kotlinx.serialization.Serializable
import java.text.Normalizer

const val MERGED_ROOM_ID_PREFIX = "merge:"
const val MERGED_CHATS_ACCOUNT_DATA_TYPE = "it.farnararo.confluo.merged_chats"
const val MERGE_INACTIVITY_THRESHOLD_MS = 30L * 60L * 1000L

fun isMergedRoomId(roomId: String): Boolean = roomId.startsWith(MERGED_ROOM_ID_PREFIX)

fun mergedRoomIdFor(groupId: String): String = "$MERGED_ROOM_ID_PREFIX$groupId"

fun extractMergedGroupId(roomId: String): String? =
    if (isMergedRoomId(roomId)) roomId.removePrefix(MERGED_ROOM_ID_PREFIX) else null

@Serializable
data class MergedChatGroup(
    val id: String,
    val customName: String = "",
    val roomIds: List<String>,
    val defaultRoomId: String? = null,
    val updatedAtMs: Long = 0L,
    val isAutoMerged: Boolean = false,
    val autoMergeKey: String? = null,
)

@Serializable
data class MergedChatsPayload(
    val groups: List<MergedChatGroup> = emptyList(),
    val dismissedSuggestionKeys: List<String> = emptyList(),
    val autoMergeEnabled: Boolean = true,
    val excludedAutoMergeKeys: List<String> = emptyList(),
    val updatedAtMs: Long = 0L,
)

data class MergeSuggestion(
    val key: String,
    val displayName: String,
    val rooms: List<ChatRoomSummary>,
)

data class DeviceContact(
    val id: Long,
    val displayName: String,
    val phones: List<String> = emptyList(),
    val nicknames: List<String> = emptyList(),
)

/**
 * Aggrega le room singole appartenenti a un [MergedChatGroup] in un'unica entry di inbox.
 * Le room non unite restano inalterate; i gruppi con meno di 2 room attive vengono mostrati come singoli.
 */
fun buildInboxEntries(
    rooms: List<ChatRoomSummary>,
    groups: List<MergedChatGroup>,
): List<ChatRoomSummary> {
    if (groups.isEmpty() || rooms.isEmpty()) return rooms

    val roomsById = rooms.associateBy { it.id }
    val consumedRoomIds = mutableSetOf<String>()
    val mergedSummaries = mutableListOf<ChatRoomSummary>()

    for (group in groups) {
        val members = group.roomIds.distinct().mapNotNull { roomsById[it] }
        if (members.size < 2) continue

        members.forEach { consumedRoomIds.add(it.id) }
        val sortedByRecent = members.sortedByDescending { it.lastTimestampMs }
        val latestRoom = sortedByRecent.first()
        val defaultRoom = group.defaultRoomId?.let { defId ->
            members.firstOrNull { it.id == defId }
        } ?: latestRoom

        val displayName = group.customName.trim().ifEmpty { defaultRoom.displayName }
        val avatarUrl = defaultRoom.avatarUrl ?: sortedByRecent.firstNotNullOfOrNull { it.avatarUrl }

        mergedSummaries += ChatRoomSummary(
            id = mergedRoomIdFor(group.id),
            displayName = displayName,
            lastMessage = latestRoom.lastMessage,
            lastTimestampMs = latestRoom.lastTimestampMs,
            unreadCount = members.sumOf { it.unreadCount },
            isMarkedUnread = members.any { it.isMarkedUnread },
            isEncrypted = members.all { it.isEncrypted },
            isDirect = members.all { it.isDirect },
            isPinned = members.any { it.isPinned },
            isLowPriority = members.all { it.isLowPriority },
            network = defaultRoom.network,
            avatarUrl = avatarUrl,
            isBridgeBotRoom = false,
            memberUserIds = members.flatMap { it.memberUserIds }.distinct(),
            joinedMembersCount = members.maxOf { it.joinedMembersCount },
            mergedGroupId = group.id,
            mergedRooms = sortedByRecent,
        )
    }

    val unmerged = rooms.filterNot { it.id in consumedRoomIds }
    return (mergedSummaries + unmerged).sortedWith(
        compareByDescending<ChatRoomSummary> { it.isPinned }
            .thenByDescending { it.lastTimestampMs },
    )
}

/**
 * Risolve la room/rete di destinazione per l'invio in una chat unita seguendo la regola di Beeper:
 * - All'apertura: se l'ultimo messaggio è recente (<= 30 min) usa quella rete;
 *   se è inattiva ed è nostro usa la default network; se è dell'interlocutore risponde sulla sua rete.
 * - A chat già aperta: un nuovo messaggio in arrivo da altri sposta il target su quella rete.
 */
fun resolveOutgoingRoomId(
    memberRooms: List<ChatRoomSummary>,
    defaultRoomId: String?,
    latestMessage: ChatMessage?,
    currentTargetRoomId: String?,
    isFirstResolution: Boolean,
    nowMs: Long,
    inactivityThresholdMs: Long = MERGE_INACTIVITY_THRESHOLD_MS,
): String? {
    if (memberRooms.isEmpty()) return null
    val validIds = memberRooms.map { it.id }.toSet()
    val validDefault = defaultRoomId?.takeIf { it in validIds }
    val fallbackRoomId = validDefault ?: memberRooms.maxByOrNull { it.lastTimestampMs }?.id

    if (isFirstResolution) {
        if (latestMessage == null || latestMessage.roomId !in validIds) {
            return fallbackRoomId
        }
        val isRecent = (nowMs - latestMessage.timestampMs) <= inactivityThresholdMs
        return when {
            isRecent -> latestMessage.roomId
            latestMessage.isOwn -> fallbackRoomId
            else -> latestMessage.roomId
        }
    }

    if (latestMessage != null && !latestMessage.isOwn && latestMessage.roomId in validIds) {
        return latestMessage.roomId
    }
    return currentTargetRoomId?.takeIf { it in validIds } ?: fallbackRoomId
}

/**
 * Unisce le timeline delle singole room membro in ordine cronologico crescente.
 */
fun mergeTimelines(timelinesByRoom: Map<String, List<ChatMessage>>): List<ChatMessage> {
    if (timelinesByRoom.isEmpty()) return emptyList()
    if (timelinesByRoom.size == 1) return timelinesByRoom.values.first()
    return timelinesByRoom.values
        .flatten()
        .sortedWith(compareBy<ChatMessage> { it.timestampMs }.thenBy { it.id })
}

/**
 * Calcola suggerimenti automatici di merge per DM su almeno 2 reti distinte
 * con stesso numero di telefono normalizzato o nome esatto di 2 parole (stile Beeper).
 */
fun computeMergeSuggestions(
    rooms: List<ChatRoomSummary>,
    existingGroups: List<MergedChatGroup>,
    dismissedKeys: Set<String>,
    deviceContacts: List<DeviceContact> = emptyList(),
): List<MergeSuggestion> {
    val alreadyMergedIds = existingGroups.flatMap { it.roomIds }.toSet()
    val candidates = rooms.filter { room ->
        isDirectMergeCandidate(room) && room.id !in alreadyMergedIds
    }

    val contactIndex = buildDeviceContactIndex(deviceContacts)
    val byContact = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    val byPhone = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    val bySortedName = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    val byHandle = linkedMapOf<String, MutableList<ChatRoomSummary>>()

    for (room in candidates) {
        val phoneKey = extractNormalizedPhoneKey(room)
        if (phoneKey != null) {
            byPhone.getOrPut("phone:$phoneKey") { mutableListOf() }.add(room)
        }
        val nameKey = extractFullNameKey(room.displayName)
        if (nameKey != null) {
            bySortedName.getOrPut("name:$nameKey") { mutableListOf() }.add(room)
        }
        val handleKey = extractHandleKey(room.displayName)
        if (handleKey != null) {
            byHandle.getOrPut("handle:$handleKey") { mutableListOf() }.add(room)
        }
        val contactId = resolveDeviceContactId(phoneKey, nameKey, handleKey, extractNameTokens(room.displayName).toSet(), contactIndex)
        if (contactId != null) {
            byContact.getOrPut("contact:$contactId") { mutableListOf() }.add(room)
        }
    }

    val results = mutableListOf<MergeSuggestion>()
    val usedRoomIds = mutableSetOf<String>()

    fun collectFrom(buckets: Map<String, List<ChatRoomSummary>>) {
        for ((key, groupRooms) in buckets) {
            if (key in dismissedKeys) continue
            val available = groupRooms.filter { it.id !in usedRoomIds }
            val distinctNetworks = available.map { it.network }.distinct()
            if (available.size < 2 || (distinctNetworks.size < 2 && distinctNetworks.singleOrNull() != BridgeNetwork.SUBITO)) continue

            val sorted = available.sortedByDescending { it.lastTimestampMs }
            val label = sorted.firstOrNull { !PHONE_ONLY_REGEX.matches(it.displayName.trim()) }?.displayName
                ?: sorted.first().displayName
            results += MergeSuggestion(
                key = key,
                displayName = label,
                rooms = sorted,
            )
            sorted.forEach { usedRoomIds.add(it.id) }
        }
    }

    collectFrom(byContact)
    collectFrom(byPhone)
    collectFrom(bySortedName)
    collectFrom(
        byHandle.filterValues { list ->
            list.any { extractNameTokens(it.displayName).size == 1 } &&
                list.any { extractNameTokens(it.displayName).size >= 2 }
        },
    )

    // Suggerimenti fuzzy: token raro (>= 5 caratteri, presente in <= 3 chat e >= 2 reti)
    // Esclude coppie con cognomi/token in conflitto (es. "Irene Guerrini" vs "Irene Giuntini"):
    // accetta solo se i token di una chat sono sottoinsieme dei token dell'altra (es. "Joseph" vs "Joseph Schito",
    // oppure "Mirco Taddei" vs "Kyoshindo Mirco Taddei").
    val tokenToRooms = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    val roomTokenSets = candidates.associate { it.id to extractNameTokens(it.displayName).toSet() }
    for (room in candidates) {
        if (room.id in usedRoomIds) continue
        val distinctTokens = roomTokenSets[room.id].orEmpty()
            .filter { it.length >= 5 && !it.all(Char::isDigit) }
        for (tok in distinctTokens) {
            tokenToRooms.getOrPut(tok) { mutableListOf() }.add(room)
        }
    }
    val fuzzyBuckets = linkedMapOf<String, List<ChatRoomSummary>>()
    for ((tok, list) in tokenToRooms) {
        if (list.size !in 2..3) continue
        val compatible = list.filter { candidate ->
            val cToks = roomTokenSets[candidate.id].orEmpty()
            list.any { other ->
                other.id != candidate.id &&
                    other.network != candidate.network &&
                    run {
                        val oToks = roomTokenSets[other.id].orEmpty()
                        cToks.isNotEmpty() && oToks.isNotEmpty() &&
                            (cToks.containsAll(oToks) || oToks.containsAll(cToks))
                    }
            }
        }
        if (compatible.size >= 2 && canMergeRoomSet(compatible)) {
            fuzzyBuckets["fuzzy:$tok"] = compatible
        }
    }
    collectFrom(fuzzyBuckets)
    return results
}

private val PHONE_ONLY_REGEX = Regex("""^\+?[\d\s\-().]{7,20}$""")
private val GHOST_PHONE_REGEX = Regex("""^@?(?:whatsapp|signal|gmessages|google_messages)_(\d{8,18})(?::|$)""", RegexOption.IGNORE_CASE)
private val BRIDGE_SUFFIX_REGEX = Regex("""\s*\((?:WA|WhatsApp|IG|Instagram|TG|Telegram|FB|Messenger|IN|LinkedIn|SMS)\)\s*$""", RegexOption.IGNORE_CASE)
private val MARKETPLACE_SEP_REGEX = Regex("""\s+·\s+""")
private val DIACRITICS_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")
private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}]+""")
private val GENERIC_NAME_BLACKLIST = setOf("chat", "utente", "empty room", "sconosciuto", "unknown", "deleted account")

private fun canMergeRoomSet(rooms: List<ChatRoomSummary>): Boolean {
    if (rooms.size < 2) return false
    val distinctNetworks = rooms.map { it.network }.distinct()
    return distinctNetworks.size >= 2 || distinctNetworks.singleOrNull() == BridgeNetwork.SUBITO
}

private fun normalizePhoneDigits(raw: String): String? {
    val digits = raw.filter { it.isDigit() }
    return if (digits.length >= 8) digits.takeLast(10) else null
}

private fun extractNormalizedPhoneKey(room: ChatRoomSummary): String? {
    for (uid in room.memberUserIds) {
        val m = GHOST_PHONE_REGEX.find(uid.trim())
        if (m != null) {
            val digits = m.groupValues[1]
            if (digits.length >= 8) return digits.takeLast(10)
        }
    }
    val rawName = room.displayName.trim().replace(BRIDGE_SUFFIX_REGEX, "").trim()
    if (PHONE_ONLY_REGEX.matches(rawName)) {
        return normalizePhoneDigits(rawName)
    }
    return null
}

private fun extractNameTokens(rawName: String): List<String> {
    var stripped = rawName.trim().replace(BRIDGE_SUFFIX_REGEX, "").trim()
    val marketplaceMatch = MARKETPLACE_SEP_REGEX.find(stripped)
    if (marketplaceMatch != null) {
        val sellerPart = stripped.substring(0, marketplaceMatch.range.first).trim()
        if (sellerPart.isNotEmpty() && sellerPart.split(" ").size <= 4) {
            stripped = sellerPart
        }
    }
    if (stripped.isEmpty() || PHONE_ONLY_REGEX.matches(stripped)) return emptyList()
    if (stripped.startsWith("@") || stripped.startsWith("!")) return emptyList()
    val noAccents = Normalizer.normalize(stripped, Normalizer.Form.NFD)
        .replace(DIACRITICS_REGEX, "")
        .lowercase()
    if (noAccents in GENERIC_NAME_BLACKLIST) return emptyList()
    return noAccents.split(NON_ALNUM_REGEX).filter { it.length >= 2 }
}

private fun extractFullNameKey(displayName: String): String? {
    val tokens = extractNameTokens(displayName)
    if (tokens.size < 2) return null
    val joined = tokens.sorted().joinToString(" ")
    return if (joined in GENERIC_NAME_BLACKLIST) null else joined
}

private fun extractHandleKey(displayName: String): String? {
    val tokens = extractNameTokens(displayName)
    if (tokens.isEmpty()) return null
    val concat = if (tokens.size == 1) tokens.first() else tokens.sorted().joinToString("")
    return if (concat.length >= 8 && concat !in GENERIC_NAME_BLACKLIST) concat else null
}

private class DeviceContactIndex(
    val byPhone: Map<String, Long>,
    val bySortedName: Map<String, Long>,
    val byHandle: Map<String, Long>,
    val byNickname: Map<String, Long>,
    val uniqueTokenSets: List<Pair<Set<String>, Long>>,
)

private fun buildDeviceContactIndex(contacts: List<DeviceContact>): DeviceContactIndex {
    if (contacts.isEmpty()) return DeviceContactIndex(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyList())
    val phoneMap = mutableMapOf<String, Long>()
    val nameCounts = mutableMapOf<String, MutableSet<Long>>()
    val handleCounts = mutableMapOf<String, MutableSet<Long>>()
    val nickCounts = mutableMapOf<String, MutableSet<Long>>()
    val tokenSetCounts = mutableMapOf<Set<String>, MutableSet<Long>>()

    for (c in contacts) {
        c.phones.forEach { p ->
            normalizePhoneDigits(p)?.let { digits -> phoneMap[digits] = c.id }
        }
        extractFullNameKey(c.displayName)?.let { nk ->
            nameCounts.getOrPut(nk) { mutableSetOf() }.add(c.id)
        }
        val cTokens = extractNameTokens(c.displayName).toSet()
        if (cTokens.size >= 2) {
            tokenSetCounts.getOrPut(cTokens) { mutableSetOf() }.add(c.id)
        }
        extractHandleKey(c.displayName)?.let { hk ->
            handleCounts.getOrPut(hk) { mutableSetOf() }.add(c.id)
        }
        c.nicknames.forEach { nick ->
            extractFullNameKey(nick)?.let { nk ->
                nickCounts.getOrPut(nk) { mutableSetOf() }.add(c.id)
            }
            extractHandleKey(nick)?.let { hk ->
                nickCounts.getOrPut(hk) { mutableSetOf() }.add(c.id)
            }
        }
    }

    return DeviceContactIndex(
        byPhone = phoneMap,
        bySortedName = nameCounts.mapNotNull { (k, ids) -> if (ids.size == 1) k to ids.first() else null }.toMap(),
        byHandle = handleCounts.mapNotNull { (k, ids) -> if (ids.size == 1) k to ids.first() else null }.toMap(),
        byNickname = nickCounts.mapNotNull { (k, ids) -> if (ids.size == 1) k to ids.first() else null }.toMap(),
        uniqueTokenSets = tokenSetCounts.mapNotNull { (toks, ids) -> if (ids.size == 1) toks to ids.first() else null },
    )
}

private fun resolveDeviceContactId(
    phoneKey: String?,
    nameKey: String?,
    handleKey: String?,
    roomTokens: Set<String>,
    index: DeviceContactIndex,
): Long? {
    if (phoneKey != null) index.byPhone[phoneKey]?.let { return it }
    if (nameKey != null) {
        index.bySortedName[nameKey]?.let { return it }
        index.byNickname[nameKey]?.let { return it }
    }
    if (handleKey != null) {
        index.byHandle[handleKey]?.let { return it }
        index.byNickname[handleKey]?.let { return it }
    }
    if (roomTokens.size >= 3) {
        val subsetMatches = index.uniqueTokenSets
            .filter { (contactTokens, _) -> roomTokens.containsAll(contactTokens) }
        if (subsetMatches.size == 1) {
            return subsetMatches.first().second
        }
    }
    return null
}

/**
 * Calcola i nuovi gruppi o espansioni da applicare in modalità auto-merge.
 * Priorità delle euristiche su DM 1-a-1 di almeno 2 reti distinte:
 * 1. Contatto univoco in rubrica Android (`contact:<id>` — collega telefono, nome, nickname, handle)
 * 2. Numero di telefono normalizzato (`phone:<last10>`)
 * 3. Nome completo normalizzato senza accenti/emoji e indipendente dall'ordine (`name:<sorted tokens>`)
 * 4. Handle/username concatenato (`handle:<concat>`, >= 8 caratteri)
 */
fun applyAutoMerge(
    rooms: List<ChatRoomSummary>,
    payload: MergedChatsPayload,
    nowMs: Long,
    deviceContacts: List<DeviceContact> = emptyList(),
    idGenerator: () -> String = { java.util.UUID.randomUUID().toString() },
): MergedChatsPayload? {
    if (!payload.autoMergeEnabled || rooms.isEmpty()) return null

    val excludedKeys = payload.excludedAutoMergeKeys.toSet()
    val roomToGroupIdx = mutableMapOf<String, Int>()
    payload.groups.forEachIndexed { idx, g ->
        g.roomIds.forEach { rid -> roomToGroupIdx[rid] = idx }
    }

    val contactIndex = buildDeviceContactIndex(deviceContacts)
    val eligibleRooms = rooms.filter(::isDirectMergeCandidate)
    val byContactKey = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    val byPhoneKey = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    val byNameKey = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    val byHandleKey = linkedMapOf<String, MutableList<ChatRoomSummary>>()

    for (room in eligibleRooms) {
        val phone = extractNormalizedPhoneKey(room)
        val name = extractFullNameKey(room.displayName)
        val handle = extractHandleKey(room.displayName)
        val roomTokens = extractNameTokens(room.displayName).toSet()
        val contactId = resolveDeviceContactId(phone, name, handle, roomTokens, contactIndex)

        if (contactId != null) {
            byContactKey.getOrPut("contact:$contactId") { mutableListOf() }.add(room)
        }
        if (phone != null) {
            byPhoneKey.getOrPut("phone:$phone") { mutableListOf() }.add(room)
        }
        if (name != null) {
            byNameKey.getOrPut("name:$name") { mutableListOf() }.add(room)
        }
        if (handle != null) {
            byHandleKey.getOrPut("handle:$handle") { mutableListOf() }.add(room)
        }
    }

    val mutableGroups = payload.groups.toMutableList()
    var changed = false

    fun mergeBuckets(buckets: Map<String, List<ChatRoomSummary>>) {
        for ((key, matchedRooms) in buckets) {
            if (key in excludedKeys) continue
            if (!canMergeRoomSet(matchedRooms)) continue

            val existingGroupIndices = matchedRooms.mapNotNull { roomToGroupIdx[it.id] }.distinct()
            if (existingGroupIndices.size > 1) {
                continue
            }

            if (existingGroupIndices.size == 1) {
                val gIdx = existingGroupIndices.first()
                val existing = mutableGroups[gIdx]
                val missingIds = matchedRooms.map { it.id }.filterNot { it in existing.roomIds }
                if (missingIds.isNotEmpty()) {
                    mutableGroups[gIdx] = existing.copy(
                        roomIds = existing.roomIds + missingIds,
                        updatedAtMs = nowMs,
                    )
                    missingIds.forEach { roomToGroupIdx[it] = gIdx }
                    changed = true
                }
            } else {
                val sorted = matchedRooms.sortedByDescending { it.lastTimestampMs }
                val newIds = sorted.map { it.id }.distinct()
                if (newIds.size >= 2) {
                    val newGroup = MergedChatGroup(
                        id = idGenerator(),
                        customName = "",
                        roomIds = newIds,
                        defaultRoomId = newIds.first(),
                        updatedAtMs = nowMs,
                        isAutoMerged = true,
                        autoMergeKey = key,
                    )
                    val newIdx = mutableGroups.size
                    mutableGroups += newGroup
                    newIds.forEach { roomToGroupIdx[it] = newIdx }
                    changed = true
                }
            }
        }
    }

    mergeBuckets(byContactKey)
    mergeBuckets(byPhoneKey)
    mergeBuckets(byNameKey)
    // Applica handle solo per collegare un username singolo a un nome di >= 2 parole (evita falsi positivi su nomi propri lunghi come "Christian" o "Domenico")
    val validHandles = byHandleKey.filterValues { list ->
        list.any { extractNameTokens(it.displayName).size == 1 } &&
            list.any { extractNameTokens(it.displayName).size >= 2 }
    }
    mergeBuckets(validHandles)

    if (!changed) return null
    return payload.copy(
        groups = mutableGroups,
        updatedAtMs = nowMs,
    )
}

fun extractAutoMergeKeysForRooms(
    rooms: List<ChatRoomSummary>,
    deviceContacts: List<DeviceContact> = emptyList(),
): List<String> = buildList {
    if (deviceContacts.isNotEmpty() && rooms.isNotEmpty()) {
        val contactIndex = buildDeviceContactIndex(deviceContacts)
        val contactKeys = rooms.map { room ->
            autoMergeKeysForRoom(room, contactIndex).firstOrNull { it.startsWith("contact:") }
        }
        // Solo se tutte le room puntano allo stesso contatto di rubrica.
        val distinctContacts = contactKeys.distinct()
        if (distinctContacts.size == 1 && distinctContacts.first() != null) add(distinctContacts.first()!!)
    }
    val phoneKeys = rooms.mapNotNull { extractNormalizedPhoneKey(it) }.distinct()
    if (phoneKeys.size == 1) add("phone:${phoneKeys.first()}")
    val nameKeys = rooms.mapNotNull { extractFullNameKey(it.displayName) }.distinct()
    if (nameKeys.size == 1) add("name:${nameKeys.first()}")
    val handleKeys = rooms.mapNotNull { extractHandleKey(it.displayName) }.distinct()
    if (handleKeys.size == 1) add("handle:${handleKeys.first()}")
}

fun isInvalidSingleWordHandleGroup(
    group: MergedChatGroup,
    roomsById: Map<String, ChatRoomSummary>,
): Boolean {
    if (!group.isAutoMerged) return false
    val key = group.autoMergeKey ?: return false
    if (!key.startsWith("handle:")) return false
    val members = group.roomIds.mapNotNull { roomsById[it] }
    if (members.isEmpty()) return false
    return members.none { extractNameTokens(it.displayName).size >= 2 }
}

private fun isDirectMergeCandidate(room: ChatRoomSummary): Boolean {
    return !room.isMerged &&
        room.isConversation &&
        room.isDirect &&
        room.network != BridgeNetwork.EMAIL
}

/** Tutte le chiavi di auto-merge (`contact:`, `phone:`, `name:`, `handle:`) che collegano una singola room. */
private fun autoMergeKeysForRoom(room: ChatRoomSummary, contactIndex: DeviceContactIndex): Set<String> {
    val phone = extractNormalizedPhoneKey(room)
    val name = extractFullNameKey(room.displayName)
    val handle = extractHandleKey(room.displayName)
    val contactId = resolveDeviceContactId(phone, name, handle, extractNameTokens(room.displayName).toSet(), contactIndex)
    return buildSet {
        contactId?.let { add("contact:$it") }
        phone?.let { add("phone:$it") }
        name?.let { add("name:$it") }
        handle?.let { add("handle:$it") }
    }
}

/**
 * Applica la modifica manuale di un gruppo unito:
 * - le room aggiunte vengono tolte dagli altri gruppi (una room sta in un solo gruppo; i gruppi
 *   rimasti con meno di 2 room vengono sciolti);
 * - per le room rimosse si escludono le chiavi di auto-merge che le ricollegherebbero al gruppo,
 *   così l'auto-merge non le riaggiunge;
 * - il gruppo diventa manuale (`isAutoMerged = false`) e non viene più ripulito dall'auto-merge.
 * Con meno di 2 room equivale a [unmergeGroupInPayload]. Restituisce null se il gruppo non esiste.
 */
fun updateGroupInPayload(
    payload: MergedChatsPayload,
    groupId: String,
    customName: String,
    defaultRoomId: String?,
    roomIds: List<String>,
    roomsById: Map<String, ChatRoomSummary>,
    nowMs: Long,
    deviceContacts: List<DeviceContact> = emptyList(),
): MergedChatsPayload? {
    val target = payload.groups.firstOrNull { it.id == groupId } ?: return null
    val distinctIds = roomIds.distinct().filter { it.isNotBlank() }
    if (distinctIds.size < 2) {
        return unmergeGroupInPayload(payload, groupId, roomsById, nowMs, deviceContacts)
    }
    val contactIndex = buildDeviceContactIndex(deviceContacts)
    val removedRooms = target.roomIds.filterNot { it in distinctIds }.mapNotNull { roomsById[it] }
    val remainingKeys = distinctIds
        .mapNotNull { roomsById[it] }
        .flatMap { autoMergeKeysForRoom(it, contactIndex) }
        .toSet()
    val newExclusions = removedRooms
        .flatMap { autoMergeKeysForRoom(it, contactIndex) }
        .filter { it in remainingKeys }
    val updatedGroups = payload.groups.mapNotNull { g ->
        if (g.id == groupId) {
            g.copy(
                customName = customName.trim(),
                roomIds = distinctIds,
                defaultRoomId = defaultRoomId?.takeIf { it in distinctIds } ?: distinctIds.first(),
                updatedAtMs = nowMs,
                isAutoMerged = false,
            )
        } else {
            val filtered = g.roomIds.filterNot { it in distinctIds }
            when {
                filtered.size == g.roomIds.size -> g
                filtered.size >= 2 -> g.copy(
                    roomIds = filtered,
                    defaultRoomId = g.defaultRoomId?.takeIf { it in filtered } ?: filtered.first(),
                    updatedAtMs = nowMs,
                )
                else -> null
            }
        }
    }
    return payload.copy(
        groups = updatedGroups,
        excludedAutoMergeKeys = (payload.excludedAutoMergeKeys + newExclusions).distinct(),
        updatedAtMs = nowMs,
    )
}

/**
 * Scioglie un gruppo ed esclude dall'auto-merge le chiavi che lo ricreerebbero
 * (chiave del gruppo, telefono/nome/handle comuni e contatto di rubrica comune).
 * Restituisce null se il gruppo non esiste.
 */
fun unmergeGroupInPayload(
    payload: MergedChatsPayload,
    groupId: String,
    roomsById: Map<String, ChatRoomSummary>,
    nowMs: Long,
    deviceContacts: List<DeviceContact> = emptyList(),
): MergedChatsPayload? {
    val targetGroup = payload.groups.firstOrNull { it.id == groupId } ?: return null
    val memberRooms = targetGroup.roomIds.mapNotNull { roomsById[it] }
    val keysToExclude = buildList {
        targetGroup.autoMergeKey?.let { add(it) }
        addAll(extractAutoMergeKeysForRooms(memberRooms, deviceContacts))
    }
    return payload.copy(
        groups = payload.groups.filterNot { it.id == groupId },
        excludedAutoMergeKeys = (payload.excludedAutoMergeKeys + keysToExclude).distinct(),
        updatedAtMs = nowMs,
    )
}

enum class MergedPayloadSource { REMOTE, LOCAL, NONE }

/**
 * Sceglie tra payload locale e remoto (account data) quello più recente.
 * [local] va passato null se in locale non è mai stato salvato nulla.
 * A parità di timestamp vince il remoto.
 */
fun pickNewerMergedPayload(local: MergedChatsPayload?, remote: MergedChatsPayload?): MergedPayloadSource = when {
    remote != null && (local == null || remote.updatedAtMs >= local.updatedAtMs) -> MergedPayloadSource.REMOTE
    local != null -> MergedPayloadSource.LOCAL
    else -> MergedPayloadSource.NONE
}

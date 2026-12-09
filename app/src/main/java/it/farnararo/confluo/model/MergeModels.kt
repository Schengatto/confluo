package it.farnararo.confluo.model

import kotlinx.serialization.Serializable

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
): List<MergeSuggestion> {
    val alreadyMergedIds = existingGroups.flatMap { it.roomIds }.toSet()
    val candidates = rooms.filter { room ->
        !room.isMerged &&
            !room.isBridgeBotRoom &&
            room.isDirect &&
            room.joinedMembersCount <= 2 &&
            room.id !in alreadyMergedIds
    }

    val byPhone = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    val byTwoWordName = linkedMapOf<String, MutableList<ChatRoomSummary>>()

    for (room in candidates) {
        val phoneKey = extractNormalizedPhoneKey(room)
        if (phoneKey != null) {
            byPhone.getOrPut("phone:$phoneKey") { mutableListOf() }.add(room)
        }
        val nameKey = extractTwoWordNameKey(room.displayName)
        if (nameKey != null) {
            byTwoWordName.getOrPut("name:$nameKey") { mutableListOf() }.add(room)
        }
    }

    val results = mutableListOf<MergeSuggestion>()
    val usedRoomIds = mutableSetOf<String>()

    fun collectFrom(buckets: Map<String, List<ChatRoomSummary>>) {
        for ((key, groupRooms) in buckets) {
            if (key in dismissedKeys) continue
            val available = groupRooms.filter { it.id !in usedRoomIds }
            val distinctNetworks = available.map { it.network }.distinct()
            if (distinctNetworks.size < 2) continue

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

    collectFrom(byPhone)
    collectFrom(byTwoWordName)
    return results
}

private val PHONE_ONLY_REGEX = Regex("""^\+?[\d\s\-().]{7,20}$""")
private val GHOST_PHONE_REGEX = Regex("""^@?(?:whatsapp|signal|gmessages|google_messages)_(\d{8,18})(?::|$)""", RegexOption.IGNORE_CASE)
private val WHITESPACE_REGEX = Regex("""\s+""")

private fun extractNormalizedPhoneKey(room: ChatRoomSummary): String? {
    for (uid in room.memberUserIds) {
        val m = GHOST_PHONE_REGEX.find(uid.trim())
        if (m != null) {
            val digits = m.groupValues[1]
            if (digits.length >= 8) return digits.takeLast(10)
        }
    }
    val rawName = room.displayName.trim()
    if (PHONE_ONLY_REGEX.matches(rawName)) {
        val digits = rawName.filter { it.isDigit() }
        if (digits.length >= 8) return digits.takeLast(10)
    }
    return null
}

/**
 * Calcola i nuovi gruppi o espansioni da applicare in modalità auto-merge.
 * Unisce SOLO DM 1-a-1 su >= 2 reti distinte che condividono un numero di telefono forte
 * (mai per solo nome, per evitare falsi positivi), rispettando [MergedChatsPayload.excludedAutoMergeKeys].
 * Ritorna `null` se non ci sono modifiche da applicare.
 */
fun applyAutoMerge(
    rooms: List<ChatRoomSummary>,
    payload: MergedChatsPayload,
    nowMs: Long,
    idGenerator: () -> String = { java.util.UUID.randomUUID().toString() },
): MergedChatsPayload? {
    if (!payload.autoMergeEnabled || rooms.isEmpty()) return null

    val excludedKeys = payload.excludedAutoMergeKeys.toSet()
    val roomToGroupIdx = mutableMapOf<String, Int>()
    payload.groups.forEachIndexed { idx, g ->
        g.roomIds.forEach { rid -> roomToGroupIdx[rid] = idx }
    }

    val eligibleRooms = rooms.filter { room ->
        !room.isMerged &&
            !room.isBridgeBotRoom &&
            room.isDirect &&
            room.joinedMembersCount <= 2
    }

    val byPhoneKey = linkedMapOf<String, MutableList<ChatRoomSummary>>()
    for (room in eligibleRooms) {
        val phone = extractNormalizedPhoneKey(room) ?: continue
        byPhoneKey.getOrPut("phone:$phone") { mutableListOf() }.add(room)
    }

    val mutableGroups = payload.groups.toMutableList()
    var changed = false

    for ((key, matchedRooms) in byPhoneKey) {
        if (key in excludedKeys) continue
        if (matchedRooms.map { it.network }.distinct().size < 2) continue

        val existingGroupIndices = matchedRooms.mapNotNull { roomToGroupIdx[it.id] }.distinct()
        if (existingGroupIndices.size > 1) {
            // Già divise in gruppi manuali distinti: non toccare.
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

    if (!changed) return null
    return payload.copy(
        groups = mutableGroups,
        updatedAtMs = nowMs,
    )
}

fun extractAutoMergePhoneKeyForRooms(rooms: List<ChatRoomSummary>): String? {
    val keys = rooms.mapNotNull { extractNormalizedPhoneKey(it) }.distinct()
    return if (keys.size == 1) "phone:${keys.first()}" else null
}

private fun extractTwoWordNameKey(displayName: String): String? {
    val clean = displayName.trim().replace(WHITESPACE_REGEX, " ")
    if (clean.isEmpty() || PHONE_ONLY_REGEX.matches(clean)) return null
    val parts = clean.split(" ")
    if (parts.size != 2) return null
    if (parts.any { it.length < 2 }) return null
    return clean.lowercase()
}

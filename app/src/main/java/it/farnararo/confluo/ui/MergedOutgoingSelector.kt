package it.farnararo.confluo.ui

import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.resolveOutgoingRoomId

/**
 * Decides when the outgoing network of an open merged chat should change.
 *
 * - The first time the merged timeline has messages, the target follows [resolveOutgoingRoomId].
 * - Afterwards it only moves when a *new* incoming message from the counterpart arrives: newer
 *   than every incoming message seen so far and not older than the moment the chat was opened
 *   (so history loaded later from another member does not count).
 * - Once the user picked a network manually, it never moves on its own again.
 *
 * Not thread-safe: use it from a single thread.
 */
internal class MergedOutgoingSelector(
    private val openedAtMs: Long,
    private val newMessageSlackMs: Long = 60_000L,
) {
    var isManuallyChosen: Boolean = false
        private set
    private var resolvedInitial = false
    private var lastSeenIncomingTs: Long? = null
    private var lastSeenIncomingId: String? = null

    fun markManualChoice() {
        isManuallyChosen = true
    }

    /**
     * Returns the room id the outgoing target should switch to, or null to keep the current one.
     */
    fun onTimelineChanged(
        merged: List<ChatMessage>,
        memberRooms: List<ChatRoomSummary>,
        defaultRoomId: String?,
        currentTargetRoomId: String?,
        nowMs: Long,
    ): String? {
        val validIds = memberRooms.map { it.id }.toSet()
        val latestIncoming = merged.lastOrNull { !it.isOwn && it.roomId in validIds }
        val isNewIncoming = latestIncoming != null && isNewerThanLastSeen(latestIncoming)
        if (latestIncoming != null && isNewIncoming) {
            lastSeenIncomingTs = latestIncoming.timestampMs
            lastSeenIncomingId = latestIncoming.id
        }

        if (!resolvedInitial) {
            if (merged.isEmpty()) return null
            resolvedInitial = true
            if (isManuallyChosen) return null
            return resolveOutgoingRoomId(
                memberRooms = memberRooms,
                defaultRoomId = defaultRoomId,
                latestMessage = merged.lastOrNull(),
                currentTargetRoomId = currentTargetRoomId,
                isFirstResolution = true,
                nowMs = nowMs,
            )?.takeIf { it != currentTargetRoomId }
        }

        if (isManuallyChosen || latestIncoming == null || !isNewIncoming) return null
        if (latestIncoming.timestampMs < openedAtMs - newMessageSlackMs) return null
        return latestIncoming.roomId.takeIf { it != currentTargetRoomId }
    }

    private fun isNewerThanLastSeen(message: ChatMessage): Boolean {
        val lastTs = lastSeenIncomingTs ?: return true
        return message.timestampMs > lastTs ||
            (message.timestampMs == lastTs && message.id != lastSeenIncomingId)
    }
}

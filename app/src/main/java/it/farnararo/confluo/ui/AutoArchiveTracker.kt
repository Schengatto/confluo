package it.farnararo.confluo.ui

import it.farnararo.confluo.model.ChatRoomSummary

/**
 * Filters the rooms selected by [it.farnararo.confluo.model.AutoArchivePolicy] so that:
 * - a room the user manually restored from the archive is not archived again until it has new
 *   activity (its last timestamp moves past the one recorded when it was restored);
 * - a room is archived at most once per last-activity timestamp, instead of re-issuing the
 *   archive call on every emission of the room list.
 *
 * Not thread-safe: use it from a single thread (the main thread in the ViewModel).
 */
internal class AutoArchiveTracker(initialRestored: Map<String, Long> = emptyMap()) {
    private val restoredByUser = HashMap(initialRestored)
    private val attempted = HashMap<String, Long>()

    /** Snapshot of rooms restored by the user (roomId -> last timestamp at restore time). */
    fun restoredSnapshot(): Map<String, Long> = HashMap(restoredByUser)

    /** Records that the user moved [roomId] out of the archive while its last activity was [lastTimestampMs]. */
    fun markRestoredByUser(roomId: String, lastTimestampMs: Long) {
        restoredByUser[roomId] = lastTimestampMs
        attempted.remove(roomId)
    }

    /** Records that the user archived [roomId] manually: it is no longer an exception. */
    fun markArchivedByUser(roomId: String) {
        restoredByUser.remove(roomId)
    }

    /**
     * Returns the ids among [candidateIds] that should actually be archived now and remembers
     * them, so the same room/timestamp pair is not returned again.
     */
    fun select(candidateIds: List<String>, roomsById: Map<String, ChatRoomSummary>): List<String> {
        val selected = candidateIds.filter { id ->
            val room = roomsById[id] ?: return@filter false
            val restoredAt = restoredByUser[id]
            if (restoredAt != null && room.lastTimestampMs <= restoredAt) return@filter false
            attempted[id] != room.lastTimestampMs
        }
        selected.forEach { id -> roomsById[id]?.let { attempted[id] = it.lastTimestampMs } }
        return selected
    }
}

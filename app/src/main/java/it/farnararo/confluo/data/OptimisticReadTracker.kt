package it.farnararo.confluo.data

import java.util.concurrent.ConcurrentHashMap

internal const val OPTIMISTIC_READ_TTL_MS = 15_000L

/**
 * Tracks rooms that the user just opened or explicitly marked as read so the UI and
 * notifications can clear unread badges immediately while the Matrix homeserver processes
 * the read receipt and echoes it back over sliding sync.
 *
 * Suppression ends automatically when:
 * - the server confirms the room has no unread messages and is not marked unread,
 * - a newer message arrives (higher timestamp or higher raw unread count),
 * - the user marks the room unread again via [clear], or
 * - [ttlMs] elapses (fallback if the network request failed).
 */
internal class OptimisticReadTracker(
    private val ttlMs: Long = OPTIMISTIC_READ_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry(
        val readAtLastTimestampMs: Long,
        val readAtUnreadCount: Int,
        val expiresAtMs: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun markRead(roomId: String, lastTimestampMs: Long, unreadCount: Int) {
        val now = clockMs()
        val normalizedUnread = unreadCount.coerceAtLeast(0)
        entries.compute(roomId) { _, existing ->
            val keepExisting = existing != null && now < existing.expiresAtMs
            if (keepExisting && lastTimestampMs <= existing.readAtLastTimestampMs) {
                Entry(
                    readAtLastTimestampMs = existing.readAtLastTimestampMs,
                    readAtUnreadCount = maxOf(existing.readAtUnreadCount, normalizedUnread),
                    expiresAtMs = now + ttlMs,
                )
            } else {
                Entry(
                    readAtLastTimestampMs = lastTimestampMs,
                    readAtUnreadCount = normalizedUnread,
                    expiresAtMs = now + ttlMs,
                )
            }
        }
    }

    fun clear(roomId: String) {
        entries.remove(roomId)
    }

    fun clearAll() {
        entries.clear()
    }

    fun shouldSuppressUnread(
        roomId: String,
        rawUnreadCount: Int,
        rawIsMarkedUnread: Boolean,
        lastTimestampMs: Long,
    ): Boolean {
        val entry = entries[roomId] ?: return false
        val now = clockMs()
        if (now >= entry.expiresAtMs) {
            entries.remove(roomId, entry)
            return false
        }
        if (rawUnreadCount <= 0 && !rawIsMarkedUnread) {
            entries.remove(roomId, entry)
            return false
        }
        val hasNewerTimestamp = lastTimestampMs > entry.readAtLastTimestampMs
        val hasIncreasedUnread = rawUnreadCount > entry.readAtUnreadCount
        if (hasNewerTimestamp || hasIncreasedUnread) {
            entries.remove(roomId, entry)
            return false
        }
        return true
    }
}

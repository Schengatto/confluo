package it.farnararo.confluo.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimisticReadTrackerTest {

    @Test
    fun suppressesUnreadUntilServerConfirmsRead() {
        var now = 10_000L
        val tracker = OptimisticReadTracker(ttlMs = 15_000L, clockMs = { now })

        tracker.markRead("!a", lastTimestampMs = 5_000L, unreadCount = 3)

        assertTrue(tracker.shouldSuppressUnread("!a", rawUnreadCount = 3, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))
        assertTrue(tracker.shouldSuppressUnread("!a", rawUnreadCount = 0, rawIsMarkedUnread = true, lastTimestampMs = 5_000L))

        // Server confirms read: suppression ends and does not linger.
        assertFalse(tracker.shouldSuppressUnread("!a", rawUnreadCount = 0, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))
        assertFalse(tracker.shouldSuppressUnread("!a", rawUnreadCount = 1, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))
    }

    @Test
    fun stopsSuppressingWhenNewerMessageArrives() {
        var now = 10_000L
        val tracker = OptimisticReadTracker(ttlMs = 15_000L, clockMs = { now })

        tracker.markRead("!a", lastTimestampMs = 5_000L, unreadCount = 2)

        assertFalse(tracker.shouldSuppressUnread("!a", rawUnreadCount = 1, rawIsMarkedUnread = false, lastTimestampMs = 5_001L))
    }

    @Test
    fun stopsSuppressingWhenUnreadCountIncreasesAtSameTimestamp() {
        var now = 10_000L
        val tracker = OptimisticReadTracker(ttlMs = 15_000L, clockMs = { now })

        tracker.markRead("!a", lastTimestampMs = 5_000L, unreadCount = 2)

        assertFalse(tracker.shouldSuppressUnread("!a", rawUnreadCount = 3, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))
    }

    @Test
    fun expiresAfterTtl() {
        var now = 10_000L
        val tracker = OptimisticReadTracker(ttlMs = 15_000L, clockMs = { now })

        tracker.markRead("!a", lastTimestampMs = 5_000L, unreadCount = 2)
        now += 14_999L
        assertTrue(tracker.shouldSuppressUnread("!a", rawUnreadCount = 2, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))

        now += 1L
        assertFalse(tracker.shouldSuppressUnread("!a", rawUnreadCount = 2, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))
    }

    @Test
    fun clearAndClearAllRemoveSuppression() {
        val tracker = OptimisticReadTracker(ttlMs = 15_000L, clockMs = { 1_000L })

        tracker.markRead("!a", lastTimestampMs = 500L, unreadCount = 1)
        tracker.markRead("!b", lastTimestampMs = 600L, unreadCount = 2)

        tracker.clear("!a")
        assertFalse(tracker.shouldSuppressUnread("!a", rawUnreadCount = 1, rawIsMarkedUnread = false, lastTimestampMs = 500L))
        assertTrue(tracker.shouldSuppressUnread("!b", rawUnreadCount = 2, rawIsMarkedUnread = false, lastTimestampMs = 600L))

        tracker.clearAll()
        assertFalse(tracker.shouldSuppressUnread("!b", rawUnreadCount = 2, rawIsMarkedUnread = false, lastTimestampMs = 600L))
    }

    @Test
    fun secondMarkReadWithZeroUnreadPreservesOriginalBaseline() {
        val tracker = OptimisticReadTracker(ttlMs = 15_000L, clockMs = { 10_000L })

        // First call from openRoom records unreadCount = 2; second call from openTimeline sees 0.
        tracker.markRead("!a", lastTimestampMs = 5_000L, unreadCount = 2)
        tracker.markRead("!a", lastTimestampMs = 5_000L, unreadCount = 0)

        assertTrue(tracker.shouldSuppressUnread("!a", rawUnreadCount = 2, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))
        assertFalse(tracker.shouldSuppressUnread("!a", rawUnreadCount = 3, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))
    }

    @Test
    fun manuallyMarkedUnreadRoomStopsSuppressingWhenRealUnreadArrivesAtSameTimestamp() {
        val tracker = OptimisticReadTracker(ttlMs = 15_000L, clockMs = { 10_000L })

        tracker.markRead("!a", lastTimestampMs = 5_000L, unreadCount = 0)
        assertTrue(tracker.shouldSuppressUnread("!a", rawUnreadCount = 0, rawIsMarkedUnread = true, lastTimestampMs = 5_000L))

        assertFalse(tracker.shouldSuppressUnread("!a", rawUnreadCount = 1, rawIsMarkedUnread = false, lastTimestampMs = 5_000L))
    }
}

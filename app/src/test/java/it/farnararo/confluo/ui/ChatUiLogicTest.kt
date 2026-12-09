package it.farnararo.confluo.ui

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatUiLogicTest {
    private fun room(id: String, lastTs: Long, network: BridgeNetwork = BridgeNetwork.MATRIX) = ChatRoomSummary(
        id = id,
        displayName = id,
        lastMessage = "msg",
        lastTimestampMs = lastTs,
        unreadCount = 0,
        isEncrypted = true,
        isDirect = true,
        isPinned = false,
        isLowPriority = false,
        network = network,
        avatarUrl = null,
        isBridgeBotRoom = false,
    )

    private fun msg(id: String, roomId: String, ts: Long, own: Boolean = false) = ChatMessage(
        id = id,
        eventId = "\$$id",
        senderId = if (own) "@me:hs" else "@other:hs",
        senderName = if (own) "Me" else "Other",
        isOwn = own,
        timestampMs = ts,
        body = id,
        kind = MessageKind.TEXT,
        roomId = roomId,
    )

    // --- AutoArchiveTracker ---

    @Test
    fun autoArchiveSkipsRoomsRestoredByUserUntilNewActivity() {
        val tracker = AutoArchiveTracker()
        val old = room("!a:hs", lastTs = 1_000L)
        tracker.markRestoredByUser("!a:hs", 1_000L)
        assertEquals(emptyList<String>(), tracker.select(listOf("!a:hs"), mapOf("!a:hs" to old)))

        val newer = old.copy(lastTimestampMs = 2_000L)
        assertEquals(listOf("!a:hs"), tracker.select(listOf("!a:hs"), mapOf("!a:hs" to newer)))
    }

    @Test
    fun autoArchiveIsAttemptedOncePerActivityTimestamp() {
        val tracker = AutoArchiveTracker()
        val rooms = mapOf("!a:hs" to room("!a:hs", 1_000L))
        assertEquals(listOf("!a:hs"), tracker.select(listOf("!a:hs"), rooms))
        assertEquals(emptyList<String>(), tracker.select(listOf("!a:hs"), rooms))
    }

    @Test
    fun autoArchiveRestoredStateSurvivesRestart() {
        val first = AutoArchiveTracker()
        first.markRestoredByUser("!a:hs", 1_000L)
        val second = AutoArchiveTracker(first.restoredSnapshot())
        assertEquals(
            emptyList<String>(),
            second.select(listOf("!a:hs"), mapOf("!a:hs" to room("!a:hs", 1_000L))),
        )
    }

    // --- MergedOutgoingSelector ---

    private val wa = room("!wa:hs", 0L, BridgeNetwork.WHATSAPP)
    private val tg = room("!tg:hs", 0L, BridgeNetwork.TELEGRAM)

    @Test
    fun outgoingDoesNotChangeOnPlainTimelineDiffs() {
        val opened = 1_000_000L
        val selector = MergedOutgoingSelector(openedAtMs = opened)
        val timeline = listOf(msg("1", "!tg:hs", opened - 10_000L))
        val first = selector.onTimelineChanged(timeline, listOf(wa, tg), "!wa:hs", "!wa:hs", opened)
        assertEquals("!tg:hs", first)
        // User now picks WhatsApp; a later diff (e.g. reaction) must not override it.
        selector.markManualChoice()
        assertNull(selector.onTimelineChanged(timeline, listOf(wa, tg), "!wa:hs", "!wa:hs", opened + 1))
    }

    @Test
    fun outgoingFollowsNewIncomingMessageWhenNotChosenManually() {
        val opened = 1_000_000L
        val selector = MergedOutgoingSelector(openedAtMs = opened)
        val initial = listOf(msg("1", "!wa:hs", opened - 10_000L))
        assertNull(selector.onTimelineChanged(initial, listOf(wa, tg), "!wa:hs", "!wa:hs", opened))
        // Same latest message again (diff without new message): no change.
        assertNull(selector.onTimelineChanged(initial, listOf(wa, tg), "!wa:hs", "!wa:hs", opened))
        val withNew = initial + msg("2", "!tg:hs", opened + 5_000L)
        assertEquals("!tg:hs", selector.onTimelineChanged(withNew, listOf(wa, tg), "!wa:hs", "!wa:hs", opened + 5_000L))
    }

    @Test
    fun outgoingIgnoresOldHistoryLoadedFromAnotherMember() {
        val opened = 100_000_000L
        val selector = MergedOutgoingSelector(openedAtMs = opened)
        val initial = listOf(msg("1", "!wa:hs", opened - 10 * 60_000L, own = true))
        selector.onTimelineChanged(initial, listOf(wa, tg), "!wa:hs", "!wa:hs", opened)
        val withHistory = initial + msg("2", "!tg:hs", opened - 5 * 60_000L)
        assertNull(selector.onTimelineChanged(withHistory, listOf(wa, tg), "!wa:hs", "!wa:hs", opened + 1))
    }

    @Test
    fun outgoingNeverMovesAfterManualChoice() {
        val opened = 1_000_000L
        val selector = MergedOutgoingSelector(openedAtMs = opened)
        selector.onTimelineChanged(listOf(msg("1", "!wa:hs", opened - 1)), listOf(wa, tg), "!wa:hs", "!wa:hs", opened)
        selector.markManualChoice()
        assertTrue(selector.isManuallyChosen)
        val withNew = listOf(msg("1", "!wa:hs", opened - 1), msg("2", "!tg:hs", opened + 1))
        assertNull(selector.onTimelineChanged(withNew, listOf(wa, tg), "!wa:hs", "!wa:hs", opened + 1))
    }

    // --- Attachment file names ---

    @Test
    fun attachmentNamesCannotEscapeTheStagingDir() {
        assertEquals("passwd", sanitizeAttachmentFileName("../../etc/passwd", "fallback"))
        assertEquals("evil.txt", sanitizeAttachmentFileName("..\\..\\evil.txt", "fallback"))
        assertEquals("fallback", sanitizeAttachmentFileName("..", "fallback"))
        assertEquals("fallback", sanitizeAttachmentFileName(null, "fallback"))
        assertEquals("fallback", sanitizeAttachmentFileName("dir/", "fallback"))
        val sanitized = sanitizeAttachmentFileName("a..b.pdf", "fallback")
        assertFalse(sanitized.contains(".."))
        assertEquals("photo.jpg", sanitizeAttachmentFileName("photo.jpg", "fallback"))
    }

    @Test
    fun longAttachmentNamesKeepTheirExtension() {
        val name = sanitizeAttachmentFileName("x".repeat(300) + ".pdf", "fallback")
        assertTrue(name.length <= 120)
        assertTrue(name.endsWith(".pdf"))
    }
}

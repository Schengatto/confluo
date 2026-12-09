package it.farnararo.confluo.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoArchivePolicyTest {
    private fun room(
        id: String,
        lastTs: Long,
        unread: Int = 0,
        pinned: Boolean = false,
        archived: Boolean = false,
        bot: Boolean = false,
    ) = ChatRoomSummary(
        id = id,
        displayName = id,
        lastMessage = "msg",
        lastTimestampMs = lastTs,
        unreadCount = unread,
        isEncrypted = true,
        isDirect = true,
        isPinned = pinned,
        isLowPriority = archived,
        network = BridgeNetwork.MATRIX,
        avatarUrl = null,
        isBridgeBotRoom = bot,
    )

    @Test
    fun inactivityRuleSkipsPinnedUnreadAndBotRooms() {
        val now = 100L * 86_400_000L
        val oldTs = now - 10L * 86_400_000L
        val recentTs = now - 2L * 86_400_000L

        val rooms = listOf(
            room("!old-read:hs", oldTs),
            room("!old-pinned:hs", oldTs, pinned = true),
            room("!old-unread:hs", oldTs, unread = 1),
            room("!old-bot:hs", oldTs, bot = true),
            room("!recent:hs", recentTs),
        )

        val result = AutoArchivePolicy.roomIdsToAutoArchive(rooms, AutoArchiveRule.DAYS_7, now)
        assertEquals(listOf("!old-read:hs"), result)
    }

    @Test
    fun onReadRuleRespectsPinnedAndBot() {
        assertTrue(
            AutoArchivePolicy.shouldAutoArchiveOnRead(
                room("!normal:hs", 1000L),
                AutoArchiveRule.ON_READ,
            ),
        )
        assertFalse(
            AutoArchivePolicy.shouldAutoArchiveOnRead(
                room("!pinned:hs", 1000L, pinned = true),
                AutoArchiveRule.ON_READ,
            ),
        )
        assertFalse(
            AutoArchivePolicy.shouldAutoArchiveOnRead(
                room("!bot:hs", 1000L, bot = true),
                AutoArchiveRule.ON_READ,
            ),
        )
    }
}

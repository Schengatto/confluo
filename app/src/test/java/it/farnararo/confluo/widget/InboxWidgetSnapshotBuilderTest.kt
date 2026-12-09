package it.farnararo.confluo.widget

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class InboxWidgetSnapshotBuilderTest {
    private fun room(
        id: String,
        name: String,
        network: BridgeNetwork = BridgeNetwork.MATRIX,
        unread: Int = 0,
        markedUnread: Boolean = false,
        ts: Long = 0L,
        bot: Boolean = false,
        archived: Boolean = false,
    ) = ChatRoomSummary(
        id = id,
        displayName = name,
        lastMessage = "msg",
        lastTimestampMs = ts,
        unreadCount = unread,
        isMarkedUnread = markedUnread,
        isEncrypted = false,
        isDirect = true,
        isPinned = false,
        isLowPriority = archived,
        network = network,
        avatarUrl = null,
        isBridgeBotRoom = bot,
    )

    @Test
    fun filtersBotsAndArchivedAndLimitsToFive() {
        val rooms = listOf(
            room(id = "!bot:hs", name = "Bot", bot = true, unread = 5, ts = 999),
            room(id = "!arch:hs", name = "Archived", archived = true, unread = 3, ts = 998),
            room(id = "!read:hs", name = "Read", unread = 0, ts = 997),
            room(id = "!r1:hs", name = "Alice", network = BridgeNetwork.WHATSAPP, unread = 2, ts = 100),
            room(id = "!r2:hs", name = "Bob", network = BridgeNetwork.TELEGRAM, unread = 1, ts = 600),
            room(id = "!r3:hs", name = "Carla", network = BridgeNetwork.SIGNAL, unread = 0, markedUnread = true, ts = 500),
            room(id = "!r4:hs", name = "Dario", network = BridgeNetwork.MATRIX, unread = 4, ts = 400),
            room(id = "!r5:hs", name = "Elena", network = BridgeNetwork.LINKEDIN, unread = 1, ts = 300),
            room(id = "!r6:hs", name = "Fabio", network = BridgeNetwork.EBAY, unread = 1, ts = 200),
        )

        val snapshot = InboxWidgetSnapshotBuilder.build(rooms)
        assertEquals(10, snapshot.totalUnread)
        assertEquals(5, snapshot.rooms.size)
        assertEquals("!r2:hs", snapshot.rooms[0].id)
        assertEquals("TG", snapshot.rooms[0].networkLabel)
        assertEquals("!r3:hs", snapshot.rooms[1].id)
        assertEquals(1, snapshot.rooms[1].unreadCount)
    }
}

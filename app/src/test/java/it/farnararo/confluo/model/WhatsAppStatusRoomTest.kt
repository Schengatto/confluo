package it.farnararo.confluo.model

import it.farnararo.confluo.push.unreadRoomsForNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppStatusRoomTest {

    private fun room(id: String, isStatus: Boolean, unread: Int = 3, lastTs: Long = 1_000L) = ChatRoomSummary(
        id = id,
        displayName = if (isStatus) "WhatsApp Status Broadcast" else "Mario",
        lastMessage = "ciao",
        lastTimestampMs = lastTs,
        unreadCount = unread,
        isEncrypted = false,
        isDirect = !isStatus,
        isPinned = false,
        isLowPriority = false,
        network = BridgeNetwork.WHATSAPP,
        avatarUrl = null,
        isBridgeBotRoom = false,
        isWhatsAppStatus = isStatus,
    )

    @Test
    fun detectsStatusRoomByNameTopicOrAlias() {
        assertTrue(BridgeNetworkDetector.isWhatsAppStatusRoom("WhatsApp Status Broadcast", null))
        assertTrue(BridgeNetworkDetector.isWhatsAppStatusRoom(null, "WhatsApp status updates from your contacts"))
        assertTrue(BridgeNetworkDetector.isWhatsAppStatusRoom(null, null, "#whatsapp_status@broadcast:example.org"))
        assertFalse(BridgeNetworkDetector.isWhatsAppStatusRoom("Mario Rossi", "WhatsApp private chat"))
        assertFalse(BridgeNetworkDetector.isWhatsAppStatusRoom(null, null, null))
    }

    @Test
    fun statusRoomIsNotAConversation() {
        assertFalse(room("s", isStatus = true).isConversation)
        assertTrue(room("c", isStatus = false).isConversation)
    }

    @Test
    fun statusRoomNeverNotifies() {
        val unread = unreadRoomsForNotification(listOf(room("s", true), room("c", false)))
        assertEquals(listOf("c"), unread.map { it.id })
    }

    @Test
    fun statusRoomIsNotAutoArchived() {
        val ids = AutoArchivePolicy.roomIdsToAutoArchive(
            rooms = listOf(room("s", true, unread = 0), room("c", false, unread = 0)),
            rule = AutoArchiveRule.DAYS_7,
            nowMs = 1_000L + 400L * 24 * 60 * 60 * 1000,
        )
        assertEquals(listOf("c"), ids)
    }
}

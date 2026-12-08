package it.farnararo.confluo.data

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectRoomLookupTest {

    private val alice = "@alice:localhost"

    private fun directRoom(id: String, displayName: String) = ChatRoomSummary(
        id = id,
        displayName = displayName,
        lastMessage = "",
        lastTimestampMs = 0L,
        unreadCount = 0,
        isEncrypted = false,
        isDirect = true,
        isPinned = false,
        isLowPriority = false,
        network = BridgeNetwork.WHATSAPP,
        avatarUrl = null,
        isBridgeBotRoom = false,
    )

    @Test
    fun reusesDmFoundByMemberWhenDisplayNameDiffersFromUserId() {
        val rooms = listOf(directRoom(id = "!dm:localhost", displayName = "Alice"))

        val roomId = findExistingDirectRoomId(alice, rooms) { "!dm:localhost" }

        assertEquals("!dm:localhost", roomId)
    }

    @Test
    fun fallsBackToDisplayNameMatchWhenSdkFindsNoDm() {
        val rooms = listOf(directRoom(id = "!dm:localhost", displayName = alice))

        val roomId = findExistingDirectRoomId(alice, rooms) { null }

        assertEquals("!dm:localhost", roomId)
    }

    @Test
    fun fallsBackToDisplayNameMatchWhenSdkLookupFails() {
        val rooms = listOf(directRoom(id = "!dm:localhost", displayName = alice))

        val roomId = findExistingDirectRoomId(alice, rooms) { error("lookup failed") }

        assertEquals("!dm:localhost", roomId)
    }

    @Test
    fun returnsNullWhenNoDmExists() {
        val rooms = listOf(directRoom(id = "!other:localhost", displayName = "Bob"))

        val roomId = findExistingDirectRoomId(alice, rooms) { null }

        assertNull(roomId)
    }
}

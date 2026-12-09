package it.farnararo.confluo.push

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class UnreadRoomsFingerprintTest {

    private fun room(id: String, lastTimestampMs: Long, isPinned: Boolean = false) = ChatRoomSummary(
        id = id,
        displayName = id,
        lastMessage = "message in $id",
        lastTimestampMs = lastTimestampMs,
        unreadCount = 1,
        isEncrypted = false,
        isDirect = true,
        isPinned = isPinned,
        isLowPriority = false,
        network = BridgeNetwork.MATRIX,
        avatarUrl = null,
        isBridgeBotRoom = false,
    )

    @Test
    fun picksMostRecentRoomEvenWhenAPinnedRoomIsListedFirst() {
        val pinned = room("!pinned", lastTimestampMs = 1_000, isPinned = true)
        val recent = room("!recent", lastTimestampMs = 5_000)

        assertEquals(recent, latestActiveRoom(listOf(pinned, recent)))
    }

    @Test
    fun newMessageInUnpinnedRoomChangesFingerprintWhilePinnedRoomIsUnread() {
        val pinned = room("!pinned", lastTimestampMs = 1_000, isPinned = true)
        val before = listOf(pinned, room("!other", lastTimestampMs = 2_000))
        val after = listOf(pinned, room("!other", lastTimestampMs = 3_000))

        assertNotEquals(unreadFingerprint(before), unreadFingerprint(after))
    }

    @Test
    fun fingerprintIsStableWhenNothingChanged() {
        val rooms = listOf(
            room("!pinned", lastTimestampMs = 1_000, isPinned = true),
            room("!other", lastTimestampMs = 2_000),
        )

        assertEquals(unreadFingerprint(rooms), unreadFingerprint(rooms.toList()))
    }

    @Test
    fun fingerprintDoesNotDependOnListOrder() {
        val pinned = room("!pinned", lastTimestampMs = 1_000, isPinned = true)
        val other = room("!other", lastTimestampMs = 2_000)

        assertEquals(unreadFingerprint(listOf(pinned, other)), unreadFingerprint(listOf(other, pinned)))
    }
}

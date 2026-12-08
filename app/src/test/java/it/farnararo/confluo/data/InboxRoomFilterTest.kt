package it.farnararo.confluo.data

import org.junit.Assert.assertEquals
import org.junit.Test
import org.matrix.rustcomponents.sdk.RoomListDynamicEntriesControllerInterface
import org.matrix.rustcomponents.sdk.RoomListEntriesDynamicFilterKind

class InboxRoomFilterTest {

    private class RecordingController : RoomListDynamicEntriesControllerInterface {
        val appliedFilters = mutableListOf<RoomListEntriesDynamicFilterKind>()

        override fun setFilter(kind: RoomListEntriesDynamicFilterKind): Boolean {
            appliedFilters.add(kind)
            return true
        }

        override fun addOnePage() = Unit

        override fun resetToOnePage() = Unit
    }

    @Test
    fun showInboxRoomsAppliesOneFilterToTheController() {
        val controller = RecordingController()

        controller.showInboxRooms()

        assertEquals(listOf(inboxRoomFilter), controller.appliedFilters)
    }

    @Test
    fun inboxFilterKeepsJoinedAndInvitedRoomsButHidesLeftOnes() {
        assertEquals(RoomListEntriesDynamicFilterKind.NonLeft, inboxRoomFilter)
    }
}

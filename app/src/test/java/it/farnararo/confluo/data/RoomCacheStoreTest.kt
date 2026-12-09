package it.farnararo.confluo.data

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RoomCacheStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `loadRooms returns empty when file does not exist`() {
        val store = RoomCacheStore(File(tempFolder.root, "missing.json"))
        assertTrue(store.loadRooms().isEmpty())
    }

    @Test
    fun `saveRooms and loadRooms round-trip preserves room fields`() {
        val store = RoomCacheStore(File(tempFolder.root, "rooms_cache.json"))
        val rooms = listOf(
            ChatRoomSummary(
                id = "!abc:example.com",
                displayName = "Mario Rossi",
                lastMessage = "Ciao!",
                lastTimestampMs = 1_700_000_000_000L,
                unreadCount = 3,
                isMarkedUnread = true,
                isEncrypted = true,
                isDirect = true,
                isPinned = true,
                isLowPriority = false,
                network = BridgeNetwork.WHATSAPP,
                avatarUrl = "mxc://example.com/avatar1",
                isBridgeBotRoom = false,
                memberUserIds = listOf("@me:example.com", "@whatsapp_123:example.com"),
                joinedMembersCount = 2,
            ),
            ChatRoomSummary(
                id = "!tgbot:example.com",
                displayName = "Telegram Bridge Bot",
                lastMessage = "Connesso",
                lastTimestampMs = 1_699_999_000_000L,
                unreadCount = 0,
                isMarkedUnread = false,
                isEncrypted = false,
                isDirect = true,
                isPinned = false,
                isLowPriority = true,
                network = BridgeNetwork.TELEGRAM,
                avatarUrl = null,
                isBridgeBotRoom = true,
                memberUserIds = listOf("@me:example.com", "@telegrambot:example.com"),
                joinedMembersCount = 2,
            ),
        )

        store.saveRooms(rooms)
        val loaded = store.loadRooms()

        assertEquals(rooms, loaded)
    }

    @Test
    fun `loadRooms ignores corrupt json and clear removes cache`() {
        val file = File(tempFolder.root, "rooms_cache.json")
        file.writeText("{not valid json")
        val store = RoomCacheStore(file)

        assertTrue(store.loadRooms().isEmpty())

        store.saveRooms(
            listOf(
                ChatRoomSummary(
                    id = "!r1:example.com",
                    displayName = "Test",
                    lastMessage = "",
                    lastTimestampMs = 1L,
                    unreadCount = 0,
                    isEncrypted = false,
                    isDirect = false,
                    isPinned = false,
                    isLowPriority = false,
                    network = BridgeNetwork.MATRIX,
                    avatarUrl = null,
                    isBridgeBotRoom = false,
                ),
            ),
        )
        assertEquals(1, store.loadRooms().size)

        store.clear()
        assertTrue(store.loadRooms().isEmpty())
    }
}

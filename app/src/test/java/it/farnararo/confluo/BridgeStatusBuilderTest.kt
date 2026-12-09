package it.farnararo.confluo

import it.farnararo.confluo.data.buildBridgeStatuses
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeStatusBuilderTest {

    private val readyNetworks = setOf(
        BridgeNetwork.WHATSAPP,
        BridgeNetwork.INSTAGRAM,
        BridgeNetwork.MESSENGER,
    )

    @Test
    fun instagramDefaultsToMetaBotWhenNoDedicatedInstagramBotExists() {
        val statuses = buildBridgeStatuses(
            summaries = emptyList(),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val instagram = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals("@metabot:example.org", instagram.botUserId)
        assertNull(instagram.roomId)
        assertFalse(instagram.isConnected)
    }

    @Test
    fun instagramReusesSharedMetaBotRoomWithoutFalseConnectedStateFromMessengerLogin() {
        val metaBotRoom = ChatRoomSummary(
            id = "!meta-room:example.org",
            displayName = "Meta bridge bot",
            lastMessage = "Successfully logged in as Mario Rossi",
            lastTimestampMs = 1000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.MESSENGER,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@metabot:example.org"),
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(metaBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val messenger = statuses.first { it.network == BridgeNetwork.MESSENGER }
        val instagram = statuses.first { it.network == BridgeNetwork.INSTAGRAM }

        assertTrue(messenger.isConnected)
        assertEquals("@metabot:example.org", instagram.botUserId)
        assertEquals("!meta-room:example.org", instagram.roomId)
        assertFalse(instagram.isConnected)
    }

    @Test
    fun instagramUsesDedicatedInstagramBotWhenPresent() {
        val igBotRoom = ChatRoomSummary(
            id = "!ig-room:example.org",
            displayName = "Instagram bridge bot",
            lastMessage = "Use `help` for help",
            lastTimestampMs = 2000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.INSTAGRAM,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@instagrambot:example.org"),
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(igBotRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val instagram = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals("@instagrambot:example.org", instagram.botUserId)
        assertEquals("!ig-room:example.org", instagram.roomId)
        assertFalse(instagram.isConnected)
    }

    @Test
    fun instagramIgnoresDeadInstagramBotRoomAndFallsBackToMetaBot() {
        val deadIgRoom = ChatRoomSummary(
            id = "!dead-ig-room:example.org",
            displayName = "Instagram bridge bot",
            lastMessage = "login",
            lastTimestampMs = 2000L,
            unreadCount = 0,
            isEncrypted = false,
            isDirect = true,
            isPinned = false,
            isLowPriority = false,
            network = BridgeNetwork.INSTAGRAM,
            avatarUrl = null,
            isBridgeBotRoom = true,
            memberUserIds = listOf("@alice:example.org", "@instagrambot:example.org"),
        )

        val statuses = buildBridgeStatuses(
            summaries = listOf(deadIgRoom),
            domain = "example.org",
            readyNetworks = readyNetworks,
        )

        val instagram = statuses.first { it.network == BridgeNetwork.INSTAGRAM }
        assertEquals("@metabot:example.org", instagram.botUserId)
        assertNull(instagram.roomId)
        assertFalse(instagram.isConnected)
    }
}

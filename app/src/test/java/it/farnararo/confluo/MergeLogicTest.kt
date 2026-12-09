package it.farnararo.confluo

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.MERGE_INACTIVITY_THRESHOLD_MS
import it.farnararo.confluo.model.MergedChatGroup
import it.farnararo.confluo.model.MessageKind
import it.farnararo.confluo.model.buildInboxEntries
import it.farnararo.confluo.model.computeMergeSuggestions
import it.farnararo.confluo.model.mergeTimelines
import it.farnararo.confluo.model.mergedRoomIdFor
import it.farnararo.confluo.model.resolveOutgoingRoomId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeLogicTest {

    private fun room(
        id: String,
        name: String,
        network: BridgeNetwork,
        ts: Long = 1000L,
        unread: Int = 0,
        pinned: Boolean = false,
        archived: Boolean = false,
        direct: Boolean = true,
        bot: Boolean = false,
        members: List<String> = emptyList(),
    ) = ChatRoomSummary(
        id = id,
        displayName = name,
        lastMessage = "msg $id",
        lastTimestampMs = ts,
        unreadCount = unread,
        isEncrypted = true,
        isDirect = direct,
        isPinned = pinned,
        isLowPriority = archived,
        network = network,
        avatarUrl = null,
        isBridgeBotRoom = bot,
        memberUserIds = members,
    )

    private fun msg(
        id: String,
        roomId: String,
        network: BridgeNetwork,
        ts: Long,
        isOwn: Boolean,
    ) = ChatMessage(
        id = id,
        eventId = id,
        senderId = if (isOwn) "@me:hs" else "@other:hs",
        senderName = if (isOwn) "Me" else "Other",
        isOwn = isOwn,
        timestampMs = ts,
        body = "body $id",
        kind = MessageKind.TEXT,
        roomId = roomId,
        network = network,
    )

    @Test
    fun `buildInboxEntries aggregates unread, latest message, pin and archive`() {
        val wa = room("!wa:hs", "Mario Rossi", BridgeNetwork.WHATSAPP, ts = 2000L, unread = 2, pinned = false, archived = false)
        val tg = room("!tg:hs", "Mario Rossi", BridgeNetwork.TELEGRAM, ts = 5000L, unread = 3, pinned = true, archived = true)
        val other = room("!sig:hs", "Anna Bianchi", BridgeNetwork.SIGNAL, ts = 3000L, unread = 1)

        val group = MergedChatGroup(
            id = "g1",
            customName = "Mario Unito",
            roomIds = listOf("!wa:hs", "!tg:hs"),
            defaultRoomId = "!wa:hs",
        )

        val inbox = buildInboxEntries(listOf(wa, tg, other), listOf(group))
        assertEquals(2, inbox.size)

        val merged = inbox.first()
        assertEquals(mergedRoomIdFor("g1"), merged.id)
        assertEquals("Mario Unito", merged.displayName)
        assertEquals(5, merged.unreadCount)
        assertEquals(5000L, merged.lastTimestampMs)
        assertEquals("msg !tg:hs", merged.lastMessage)
        assertTrue(merged.isPinned)
        assertFalse(merged.isLowPriority)
        assertEquals(BridgeNetwork.WHATSAPP, merged.network)
        assertEquals(2, merged.mergedRooms.size)
    }

    @Test
    fun `resolveOutgoingRoomId follows 30 minute Beeper routing rules`() {
        val wa = room("!wa:hs", "Mario", BridgeNetwork.WHATSAPP, ts = 1000L)
        val tg = room("!tg:hs", "Mario", BridgeNetwork.TELEGRAM, ts = 2000L)
        val members = listOf(wa, tg)
        val now = 10_000_000L

        // Recent message (<30 min) -> use latest message's room
        val recentOwnTg = msg("e1", "!tg:hs", BridgeNetwork.TELEGRAM, now - 60_000L, isOwn = true)
        assertEquals(
            "!tg:hs",
            resolveOutgoingRoomId(members, "!wa:hs", recentOwnTg, null, isFirstResolution = true, nowMs = now),
        )

        // Quiet chat (>30 min) & own message last -> honor defaultRoomId
        val oldOwnTg = msg("e2", "!tg:hs", BridgeNetwork.TELEGRAM, now - MERGE_INACTIVITY_THRESHOLD_MS - 10_000L, isOwn = true)
        assertEquals(
            "!wa:hs",
            resolveOutgoingRoomId(members, "!wa:hs", oldOwnTg, null, isFirstResolution = true, nowMs = now),
        )

        // Quiet chat (>30 min) & their message last -> reply on their network
        val oldIncomingTg = msg("e3", "!tg:hs", BridgeNetwork.TELEGRAM, now - MERGE_INACTIVITY_THRESHOLD_MS - 10_000L, isOwn = false)
        assertEquals(
            "!tg:hs",
            resolveOutgoingRoomId(members, "!wa:hs", oldIncomingTg, null, isFirstResolution = true, nowMs = now),
        )

        // Live chat -> incoming message retargets, own message keeps current target
        val liveIncomingWa = msg("e4", "!wa:hs", BridgeNetwork.WHATSAPP, now, isOwn = false)
        assertEquals(
            "!wa:hs",
            resolveOutgoingRoomId(members, "!tg:hs", liveIncomingWa, "!tg:hs", isFirstResolution = false, nowMs = now),
        )
        val liveOwnWa = msg("e5", "!wa:hs", BridgeNetwork.WHATSAPP, now, isOwn = true)
        assertEquals(
            "!tg:hs",
            resolveOutgoingRoomId(members, "!wa:hs", liveOwnWa, "!tg:hs", isFirstResolution = false, nowMs = now),
        )
    }

    @Test
    fun `computeMergeSuggestions matches phone and two-word names across networks`() {
        val waPhone = room("!wa:hs", "+39 333 1234567", BridgeNetwork.WHATSAPP, members = listOf("@whatsapp_393331234567:hs"))
        val sigPhone = room("!sig:hs", "Luca", BridgeNetwork.SIGNAL, members = listOf("@signal_393331234567:hs"))
        val igName = room("!ig:hs", "Giulia  Verdi", BridgeNetwork.INSTAGRAM)
        val tgName = room("!tg:hs", "giulia verdi", BridgeNetwork.TELEGRAM)
        val singleWordA = room("!x1:hs", "Alex", BridgeNetwork.WHATSAPP)
        val singleWordB = room("!x2:hs", "Alex", BridgeNetwork.TELEGRAM)

        val suggestions = computeMergeSuggestions(
            rooms = listOf(waPhone, sigPhone, igName, tgName, singleWordA, singleWordB),
            existingGroups = emptyList(),
            dismissedKeys = emptySet(),
        )

        assertEquals(2, suggestions.size)
        assertTrue(suggestions.any { it.key.startsWith("phone:") && it.rooms.size == 2 })
        assertTrue(suggestions.any { it.key == "name:giulia verdi" && it.rooms.size == 2 })
    }

    @Test
    fun `mergeTimelines sorts messages chronologically across rooms`() {
        val m1 = msg("1", "!wa:hs", BridgeNetwork.WHATSAPP, 100L, false)
        val m2 = msg("2", "!tg:hs", BridgeNetwork.TELEGRAM, 200L, true)
        val m3 = msg("3", "!wa:hs", BridgeNetwork.WHATSAPP, 300L, false)

        val merged = mergeTimelines(
            mapOf(
                "!wa:hs" to listOf(m1, m3),
                "!tg:hs" to listOf(m2),
            ),
        )
        assertEquals(listOf("1", "2", "3"), merged.map { it.id })
    }
}

package it.farnararo.confluo

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatMessage
import it.farnararo.confluo.model.ChatRoomSummary
import it.farnararo.confluo.model.DeviceContact
import it.farnararo.confluo.model.MERGE_INACTIVITY_THRESHOLD_MS
import it.farnararo.confluo.model.MergedChatGroup
import it.farnararo.confluo.model.MergedChatsPayload
import it.farnararo.confluo.model.MessageKind
import it.farnararo.confluo.model.applyAutoMerge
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
        joinedMembersCount: Int = 2,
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
        joinedMembersCount = joinedMembersCount,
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

    @Test
    fun `applyAutoMerge merges same phone and full names across networks, ignores single or generic names, and honors exclusions`() {
        val wa = room("!wa:hs", "Luca", BridgeNetwork.WHATSAPP, ts = 3000L, members = listOf("@whatsapp_393331234567:hs"))
        val sig = room("!sig:hs", "+39 333 1234567", BridgeNetwork.SIGNAL, ts = 2000L, members = listOf("@signal_393331234567:hs"))
        val sms = room("!sms:hs", "Luca", BridgeNetwork.GOOGLE_MESSAGES, ts = 4000L, members = listOf("@gmessages_393331234567:hs"))
        val tg = room("!tg:hs", "Marco Rossi", BridgeNetwork.TELEGRAM, ts = 1000L, members = listOf("@telegram_393331234567:hs"))
        val igSameName = room("!ig:hs", "marco  rossi", BridgeNetwork.INSTAGRAM, ts = 1000L)
        val singleA = room("!s1:hs", "Alex", BridgeNetwork.WHATSAPP, ts = 1000L)
        val singleB = room("!s2:hs", "Alex", BridgeNetwork.TELEGRAM, ts = 1000L)
        val genericA = room("!g1:hs", "Empty Room", BridgeNetwork.WHATSAPP, ts = 1000L)
        val genericB = room("!g2:hs", "Empty Room", BridgeNetwork.INSTAGRAM, ts = 1000L)

        // 1. Auto-merge disabled -> returns null
        val disabled = applyAutoMerge(
            rooms = listOf(wa, sig, tg, igSameName),
            payload = MergedChatsPayload(autoMergeEnabled = false),
            nowMs = 5000L,
        )
        assertEquals(null, disabled)

        // 2. Auto-merge enabled -> merges wa+sig by phone AND tg+igSameName by full name; ignores single/generic names
        var seq = 0
        val firstPass = applyAutoMerge(
            rooms = listOf(wa, sig, tg, igSameName, singleA, singleB, genericA, genericB),
            payload = MergedChatsPayload(autoMergeEnabled = true),
            nowMs = 5000L,
            idGenerator = { "auto-${++seq}" },
        )!!
        assertEquals(2, firstPass.groups.size)
        val phoneGroup = firstPass.groups.first { it.autoMergeKey == "phone:3331234567" }
        assertEquals(setOf("!wa:hs", "!sig:hs"), phoneGroup.roomIds.toSet())
        assertTrue(phoneGroup.isAutoMerged)

        val nameGroup = firstPass.groups.first { it.autoMergeKey == "name:marco rossi" }
        assertEquals(setOf("!tg:hs", "!ig:hs"), nameGroup.roomIds.toSet())
        assertTrue(nameGroup.isAutoMerged)

        // 3. New third network arrives for same phone -> expands existing group
        val expanded = applyAutoMerge(
            rooms = listOf(wa, sig, sms, tg, igSameName),
            payload = firstPass,
            nowMs = 6000L,
        )!!
        assertEquals(2, expanded.groups.size)
        val expandedPhone = expanded.groups.first { it.autoMergeKey == "phone:3331234567" }
        assertEquals(setOf("!wa:hs", "!sig:hs", "!sms:hs"), expandedPhone.roomIds.toSet())

        // 4. Excluded keys (e.g. after unmerge) -> does not re-merge
        val excluded = applyAutoMerge(
            rooms = listOf(wa, sig, sms, tg, igSameName),
            payload = MergedChatsPayload(
                autoMergeEnabled = true,
                excludedAutoMergeKeys = listOf("phone:3331234567", "name:marco rossi"),
            ),
            nowMs = 7000L,
        )
        assertEquals(null, excluded)
    }

    @Test
    fun `applyAutoMerge includes bridge DM rooms with 3 members when bot is present`() {
        val waWithBot = room("!wa3:hs", "Elena", BridgeNetwork.WHATSAPP, joinedMembersCount = 3, members = listOf("@whatsapp_393339998877:hs", "@whatsappbot:hs"))
        val sigWithBot = room("!sig3:hs", "Elena", BridgeNetwork.SIGNAL, joinedMembersCount = 3, members = listOf("@signal_393339998877:hs", "@signalbot:hs"))

        val res = applyAutoMerge(
            rooms = listOf(waWithBot, sigWithBot),
            payload = MergedChatsPayload(autoMergeEnabled = true),
            nowMs = 1000L,
            idGenerator = { "auto-3" },
        )!!
        assertEquals(1, res.groups.size)
        assertEquals(setOf("!wa3:hs", "!sig3:hs"), res.groups.first().roomIds.toSet())
    }

    @Test
    fun `applyAutoMerge matches reversed names, accents, handles and DeviceContact bridge`() {
        val waReversed = room("!waRev:hs", "Rossi Nicolò (WA)", BridgeNetwork.WHATSAPP)
        val igAccent = room("!igAcc:hs", "Nicolo Rossi", BridgeNetwork.INSTAGRAM)
        val tgHandle = room("!tgH:hs", "nicolorossi", BridgeNetwork.TELEGRAM)

        val waPhoneOnly = room("!waNum:hs", "+39 333 5556677", BridgeNetwork.WHATSAPP, members = listOf("@whatsapp_393335556677:hs"))
        val fbContactName = room("!fbName:hs", "Ema Cecconi", BridgeNetwork.MESSENGER)
        val contacts = listOf(
            DeviceContact(
                id = 42L,
                displayName = "Emanuele Cecconi",
                phones = listOf("+39 333 5556677"),
                nicknames = listOf("Ema Cecconi"),
            ),
        )

        var seq = 0
        val res = applyAutoMerge(
            rooms = listOf(waReversed, igAccent, tgHandle, waPhoneOnly, fbContactName),
            payload = MergedChatsPayload(autoMergeEnabled = true),
            nowMs = 1000L,
            deviceContacts = contacts,
            idGenerator = { "auto-${++seq}" },
        )!!

        assertEquals(2, res.groups.size)
        val contactGroup = res.groups.first { it.autoMergeKey == "contact:42" }
        assertEquals(setOf("!waNum:hs", "!fbName:hs"), contactGroup.roomIds.toSet())

        val nameGroup = res.groups.first { it.autoMergeKey == "name:nicolo rossi" }
        assertEquals(setOf("!waRev:hs", "!igAcc:hs", "!tgH:hs"), nameGroup.roomIds.toSet())
    }

    @Test
    fun `applyAutoMerge does not merge long single first names like Christian or Domenico`() {
        val waChristian = room("!c1:hs", "Christian", BridgeNetwork.WHATSAPP)
        val igChristian = room("!c2:hs", "Christian", BridgeNetwork.INSTAGRAM)
        val tgDomenico = room("!d1:hs", "Domenico", BridgeNetwork.TELEGRAM)
        val fbDomenico = room("!d2:hs", "Domenico", BridgeNetwork.MESSENGER)

        val res = applyAutoMerge(
            rooms = listOf(waChristian, igChristian, tgDomenico, fbDomenico),
            payload = MergedChatsPayload(autoMergeEnabled = true),
            nowMs = 1000L,
        )
        assertEquals(null, res)
    }

    @Test
    fun `applyAutoMerge supports DeviceContact subset tokens, Subito intra-network, and fuzzy suggestions`() {
        val fbPrefix = room("!fb1:hs", "Kyoshindo Mirco Taddei", BridgeNetwork.MESSENGER)
        val waPhone = room("!wa1:hs", "+39 333 7778899", BridgeNetwork.WHATSAPP, members = listOf("@whatsapp_393337778899:hs"))
        val contacts = listOf(
            DeviceContact(id = 99L, displayName = "Mirco Taddei", phones = listOf("+39 333 7778899")),
        )

        val sb1 = room("!sb1:hs", "Paolo Priarone", BridgeNetwork.SUBITO, ts = 100L)
        val sb2 = room("!sb2:hs", "Paolo Priarone", BridgeNetwork.SUBITO, ts = 200L)

        var seq = 0
        val merged = applyAutoMerge(
            rooms = listOf(fbPrefix, waPhone, sb1, sb2),
            payload = MergedChatsPayload(autoMergeEnabled = true),
            nowMs = 1000L,
            deviceContacts = contacts,
            idGenerator = { "auto-${++seq}" },
        )!!

        assertEquals(2, merged.groups.size)
        assertEquals(setOf("!fb1:hs", "!wa1:hs"), merged.groups.first { it.autoMergeKey == "contact:99" }.roomIds.toSet())
        assertEquals(setOf("!sb1:hs", "!sb2:hs"), merged.groups.first { it.autoMergeKey == "name:paolo priarone" }.roomIds.toSet())

        // Fuzzy suggestion only when tokens are a subset (e.g. single name vs full name), NEVER conflicting surnames
        val igJoseph = room("!igJ:hs", "Joseph", BridgeNetwork.INSTAGRAM)
        val tgJoseph = room("!tgJ:hs", "Joseph Schito", BridgeNetwork.TELEGRAM)
        val waIrene = room("!waI:hs", "Irene Guerrini", BridgeNetwork.WHATSAPP)
        val fbIrene = room("!fbI:hs", "Irene Giuntini", BridgeNetwork.MESSENGER)
        val suggestions = computeMergeSuggestions(
            rooms = listOf(igJoseph, tgJoseph, waIrene, fbIrene),
            existingGroups = emptyList(),
            dismissedKeys = emptySet(),
        )
        assertEquals(1, suggestions.size)
        assertEquals("fuzzy:joseph", suggestions.first().key)
    }

    @Test
    fun emailThreadRoomsAreNeverMergeSuggestions() {
        val emailThread = room("!em:hs", "Mario Rossi", BridgeNetwork.EMAIL, members = listOf("@emailbot:hs", "@email_mario_gmail.com:hs"))
        val whatsApp = room("!wa:hs", "Mario Rossi", BridgeNetwork.WHATSAPP)

        val suggestions = computeMergeSuggestions(
            rooms = listOf(emailThread, whatsApp),
            existingGroups = emptyList(),
            dismissedKeys = emptySet(),
        )

        assertTrue(suggestions.none { suggestion -> suggestion.rooms.any { it.id == "!em:hs" } })
    }

    @Test
    fun emailThreadRoomsAreNeverAutoMerged() {
        val emailThread = room("!em:hs", "Mario Rossi", BridgeNetwork.EMAIL)
        val whatsApp = room("!wa:hs", "Mario Rossi", BridgeNetwork.WHATSAPP)

        val merged = applyAutoMerge(
            rooms = listOf(emailThread, whatsApp),
            payload = MergedChatsPayload(autoMergeEnabled = true),
            nowMs = 1000L,
        )

        assertTrue(merged == null || merged.groups.none { "!em:hs" in it.roomIds })
    }
}

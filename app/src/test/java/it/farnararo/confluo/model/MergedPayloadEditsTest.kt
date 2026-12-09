package it.farnararo.confluo.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MergedPayloadEditsTest {

    private fun room(
        id: String,
        name: String,
        network: BridgeNetwork,
        ts: Long = 1000L,
        members: List<String> = emptyList(),
    ) = ChatRoomSummary(
        id = id,
        displayName = name,
        lastMessage = "msg $id",
        lastTimestampMs = ts,
        unreadCount = 0,
        isEncrypted = true,
        isDirect = true,
        isPinned = false,
        isLowPriority = false,
        network = network,
        avatarUrl = null,
        isBridgeBotRoom = false,
        memberUserIds = members,
    )

    private val wa = room("!wa:hs", "Luca", BridgeNetwork.WHATSAPP, members = listOf("@whatsapp_393331234567:hs"))
    private val sig = room("!sig:hs", "+39 333 1234567", BridgeNetwork.SIGNAL, members = listOf("@signal_393331234567:hs"))
    private val sms = room("!sms:hs", "Luca", BridgeNetwork.GOOGLE_MESSAGES, members = listOf("@gmessages_393331234567:hs"))
    private val tg = room("!tg:hs", "Marco Rossi", BridgeNetwork.TELEGRAM)
    private val ig = room("!ig:hs", "Marco Rossi", BridgeNetwork.INSTAGRAM)
    private val all = listOf(wa, sig, sms, tg, ig)
    private val byId = all.associateBy { it.id }

    private fun autoMerged(): MergedChatsPayload {
        var seq = 0
        return applyAutoMerge(
            rooms = all,
            payload = MergedChatsPayload(autoMergeEnabled = true),
            nowMs = 1000L,
            idGenerator = { "auto-${++seq}" },
        )!!
    }

    @Test
    fun `room removed from an auto group is not re-added by auto-merge`() {
        val payload = autoMerged()
        val phoneGroup = payload.groups.first { it.autoMergeKey == "phone:3331234567" }
        assertEquals(setOf("!wa:hs", "!sig:hs", "!sms:hs"), phoneGroup.roomIds.toSet())

        val edited = updateGroupInPayload(
            payload = payload,
            groupId = phoneGroup.id,
            customName = " Luca ",
            defaultRoomId = "!sig:hs",
            roomIds = listOf("!wa:hs", "!sig:hs"),
            roomsById = byId,
            nowMs = 2000L,
        )!!
        val group = edited.groups.first { it.id == phoneGroup.id }
        assertEquals(listOf("!wa:hs", "!sig:hs"), group.roomIds)
        assertEquals("Luca", group.customName)
        assertEquals("!sig:hs", group.defaultRoomId)
        assertFalse(group.isAutoMerged)
        assertTrue("phone:3331234567" in edited.excludedAutoMergeKeys)
        assertEquals(2000L, edited.updatedAtMs)

        // L'auto-merge successivo non deve riaggiungere !sms:hs.
        val reapplied = applyAutoMerge(rooms = all, payload = edited, nowMs = 3000L)
        val after = reapplied ?: edited
        assertFalse(after.groups.any { "!sms:hs" in it.roomIds })
    }

    @Test
    fun `adding a room that belongs to another group moves it`() {
        val payload = MergedChatsPayload(
            groups = listOf(
                MergedChatGroup(id = "a", roomIds = listOf("!wa:hs", "!sig:hs", "!sms:hs"), defaultRoomId = "!sms:hs"),
                MergedChatGroup(id = "b", roomIds = listOf("!tg:hs", "!ig:hs")),
            ),
        )

        val edited = updateGroupInPayload(
            payload = payload,
            groupId = "b",
            customName = "",
            defaultRoomId = null,
            roomIds = listOf("!tg:hs", "!ig:hs", "!sms:hs"),
            roomsById = byId,
            nowMs = 2000L,
        )!!

        val a = edited.groups.first { it.id == "a" }
        assertEquals(listOf("!wa:hs", "!sig:hs"), a.roomIds)
        assertEquals("!wa:hs", a.defaultRoomId)
        val b = edited.groups.first { it.id == "b" }
        assertEquals(listOf("!tg:hs", "!ig:hs", "!sms:hs"), b.roomIds)
        // Ogni room compare in un solo gruppo.
        val allIds = edited.groups.flatMap { it.roomIds }
        assertEquals(allIds.size, allIds.toSet().size)
    }

    @Test
    fun `stealing rooms dissolves a group left with fewer than two rooms`() {
        val payload = MergedChatsPayload(
            groups = listOf(
                MergedChatGroup(id = "a", roomIds = listOf("!wa:hs", "!sig:hs")),
                MergedChatGroup(id = "b", roomIds = listOf("!tg:hs", "!ig:hs")),
            ),
        )

        val edited = updateGroupInPayload(
            payload = payload,
            groupId = "b",
            customName = "",
            defaultRoomId = null,
            roomIds = listOf("!tg:hs", "!ig:hs", "!wa:hs"),
            roomsById = byId,
            nowMs = 2000L,
        )!!

        assertEquals(listOf("b"), edited.groups.map { it.id })
    }

    @Test
    fun `editing down to one room unmerges the group`() {
        val payload = autoMerged()
        val nameGroup = payload.groups.first { it.autoMergeKey == "name:marco rossi" }

        val edited = updateGroupInPayload(
            payload = payload,
            groupId = nameGroup.id,
            customName = "",
            defaultRoomId = null,
            roomIds = listOf("!tg:hs"),
            roomsById = byId,
            nowMs = 2000L,
        )!!

        assertFalse(edited.groups.any { it.id == nameGroup.id })
        assertTrue("name:marco rossi" in edited.excludedAutoMergeKeys)
    }

    @Test
    fun `unknown group is a no-op`() {
        assertNull(updateGroupInPayload(MergedChatsPayload(), "x", "", null, listOf("!a", "!b"), byId, 1L))
        assertNull(unmergeGroupInPayload(MergedChatsPayload(), "x", byId, 1L))
    }

    @Test
    fun `unmerge excludes the shared device contact key`() {
        val waNum = room("!waNum:hs", "+39 333 5556677", BridgeNetwork.WHATSAPP, members = listOf("@whatsapp_393335556677:hs"))
        val fbName = room("!fbName:hs", "Ema Cecconi", BridgeNetwork.MESSENGER)
        val contacts = listOf(
            DeviceContact(id = 42L, displayName = "Emanuele Cecconi", phones = listOf("+39 333 5556677"), nicknames = listOf("Ema Cecconi")),
        )
        val payload = MergedChatsPayload(
            groups = listOf(MergedChatGroup(id = "manual", roomIds = listOf("!waNum:hs", "!fbName:hs"))),
        )

        val unmerged = unmergeGroupInPayload(
            payload = payload,
            groupId = "manual",
            roomsById = listOf(waNum, fbName).associateBy { it.id },
            nowMs = 2000L,
            deviceContacts = contacts,
        )!!

        assertTrue(unmerged.groups.isEmpty())
        assertTrue("contact:42" in unmerged.excludedAutoMergeKeys)
        assertNull(
            applyAutoMerge(
                rooms = listOf(waNum, fbName),
                payload = unmerged,
                nowMs = 3000L,
                deviceContacts = contacts,
            ),
        )
    }

    @Test
    fun `newer payload wins and remote wins ties`() {
        val older = MergedChatsPayload(updatedAtMs = 1000L)
        val newer = MergedChatsPayload(updatedAtMs = 2000L)

        assertEquals(MergedPayloadSource.NONE, pickNewerMergedPayload(local = null, remote = null))
        assertEquals(MergedPayloadSource.REMOTE, pickNewerMergedPayload(local = null, remote = older))
        assertEquals(MergedPayloadSource.LOCAL, pickNewerMergedPayload(local = older, remote = null))
        assertEquals(MergedPayloadSource.REMOTE, pickNewerMergedPayload(local = older, remote = newer))
        assertEquals(MergedPayloadSource.LOCAL, pickNewerMergedPayload(local = newer, remote = older))
        assertEquals(MergedPayloadSource.REMOTE, pickNewerMergedPayload(local = older, remote = older.copy()))
    }
}

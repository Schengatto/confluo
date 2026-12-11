package it.farnararo.confluo.push

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnreadRoomsFingerprintTest {

    private fun room(
        id: String,
        lastTimestampMs: Long,
        unreadCount: Int = 1,
        isPinned: Boolean = false,
        isMarkedUnread: Boolean = false,
        isLowPriority: Boolean = false,
        isBridgeBotRoom: Boolean = false,
    ) = ChatRoomSummary(
        id = id,
        displayName = id,
        lastMessage = "message in $id",
        lastTimestampMs = lastTimestampMs,
        unreadCount = unreadCount,
        isMarkedUnread = isMarkedUnread,
        isEncrypted = false,
        isDirect = true,
        isPinned = isPinned,
        isLowPriority = isLowPriority,
        network = BridgeNetwork.MATRIX,
        avatarUrl = null,
        isBridgeBotRoom = isBridgeBotRoom,
    )

    @Test
    fun picksMostRecentRoomEvenWhenAPinnedRoomIsListedFirst() {
        val pinned = room("!pinned", lastTimestampMs = 1_000, isPinned = true)
        val recent = room("!recent", lastTimestampMs = 5_000)

        assertEquals(recent, latestActiveRoom(listOf(pinned, recent)))
    }

    @Test
    fun everyUnreadRoomIsNewWhenNothingWasSeenBefore() {
        val rooms = listOf(room("!a", 1_000), room("!b", 2_000))

        assertEquals(rooms, roomsWithNewActivity(rooms, emptyMap()))
    }

    @Test
    fun nothingIsNewWhenStateIsUnchanged() {
        val rooms = listOf(room("!a", 1_000), room("!b", 2_000))

        assertTrue(roomsWithNewActivity(rooms, unreadStateOf(rooms)).isEmpty())
    }

    @Test
    fun readingOneRoomDoesNotReNotifyTheOthers() {
        val before = listOf(room("!a", 1_000), room("!b", 2_000), room("!c", 3_000))
        val seen = unreadStateOf(before)
        // "!b" è stata letta: sparisce dalle non lette, le altre restano invariate.
        val after = listOf(room("!a", 1_000), room("!c", 3_000))

        assertTrue(roomsWithNewActivity(after, seen).isEmpty())
    }

    @Test
    fun newMessageInOneRoomIsDetectedWhileAnotherStaysUnread() {
        val pinned = room("!pinned", lastTimestampMs = 1_000, isPinned = true)
        val seen = unreadStateOf(listOf(pinned, room("!other", 2_000)))
        val after = listOf(pinned, room("!other", 3_000, unreadCount = 2))

        assertEquals(listOf("!other"), roomsWithNewActivity(after, seen).map { it.id })
    }

    @Test
    fun higherUnreadCountWithSameTimestampIsNew() {
        val seen = unreadStateOf(listOf(room("!a", 1_000, unreadCount = 1)))

        assertEquals(1, roomsWithNewActivity(listOf(room("!a", 1_000, unreadCount = 3)), seen).size)
    }

    @Test
    fun roomReadAndThenWrittenAgainIsNew() {
        val seen = unreadStateOf(listOf(room("!b", 2_000)))
        val afterRead = unreadStateOf(emptyList())
        val again = listOf(room("!a", 5_000))

        assertTrue(seen.isNotEmpty())
        assertEquals(listOf("!a"), roomsWithNewActivity(again, afterRead).map { it.id })
    }

    @Test
    fun filtersBotsArchivedAndReadRooms() {
        val rooms = listOf(
            room("!unread", 1_000),
            room("!marked", 1_000, unreadCount = 0, isMarkedUnread = true),
            room("!read", 1_000, unreadCount = 0),
            room("!archived", 1_000, isLowPriority = true),
            room("!bot", 1_000, isBridgeBotRoom = true),
        )

        assertEquals(listOf("!unread", "!marked"), unreadRoomsForNotification(rooms).map { it.id })
    }

    @Test
    fun seenStateRoundTripsAndIgnoresLegacyFingerprint() {
        val state = unreadStateOf(listOf(room("!a:hs", 1_000, unreadCount = 4), room("!b:hs", 2_000)))

        assertEquals(state, decodeSeenUnreadState(encodeSeenUnreadState(state)))
        assertTrue(decodeSeenUnreadState("!a:hs:1000:2").isEmpty())
        assertTrue(decodeSeenUnreadState(null).isEmpty())
    }

    @Test
    fun encodingDoesNotDependOnListOrder() {
        val a = room("!a", 1_000)
        val b = room("!b", 2_000)

        assertEquals(
            encodeSeenUnreadState(unreadStateOf(listOf(a, b))),
            encodeSeenUnreadState(unreadStateOf(listOf(b, a))),
        )
    }

    @Test
    fun resolveActionCancelsWhenNoUnreadRoomsRemain() {
        val previous = unreadStateOf(listOf(room("!a", 1_000, unreadCount = 2)))

        val action = resolveUnreadNotificationAction(
            unreadRooms = emptyList(),
            previous = previous,
            hasActiveNotification = true,
        )

        assertEquals(UnreadNotificationAction.Cancel, action)
    }

    @Test
    fun resolveActionSilentlyRefreshesActiveNotificationWhenOneRoomIsRead() {
        val roomA = room("!a", 1_000, unreadCount = 2)
        val roomB = room("!b", 2_000, unreadCount = 1)
        val previous = unreadStateOf(listOf(roomA, roomB))

        // !b è stata letta, resta solo !a e la notifica di sistema è ancora visibile.
        val action = resolveUnreadNotificationAction(
            unreadRooms = listOf(roomA),
            previous = previous,
            hasActiveNotification = true,
        )

        assertEquals(
            UnreadNotificationAction.Show(
                topRoom = roomA,
                totalUnread = 2,
                unreadRoomCount = 1,
                silent = true,
            ),
            action,
        )
    }

    @Test
    fun resolveActionDoesNotRecreateDismissedNotificationAfterRead() {
        val roomA = room("!a", 1_000, unreadCount = 2)
        val roomB = room("!b", 2_000, unreadCount = 1)
        val previous = unreadStateOf(listOf(roomA, roomB))

        val action = resolveUnreadNotificationAction(
            unreadRooms = listOf(roomA),
            previous = previous,
            hasActiveNotification = false,
        )

        assertEquals(UnreadNotificationAction.NoOp, action)
    }

    @Test
    fun resolveActionAlertsOnNewActivity() {
        val roomA = room("!a", 1_000, unreadCount = 1)
        val roomB = room("!b", 3_000, unreadCount = 2)
        val previous = unreadStateOf(listOf(roomA))

        val action = resolveUnreadNotificationAction(
            unreadRooms = listOf(roomA, roomB),
            previous = previous,
            hasActiveNotification = true,
        )

        assertEquals(
            UnreadNotificationAction.Show(
                topRoom = roomB,
                totalUnread = 3,
                unreadRoomCount = 2,
                silent = false,
            ),
            action,
        )
    }

    @Test
    fun pruneSeenStateDropsReadRoomWithoutMaskingUnnotifiedActivity() {
        val previous = unreadStateOf(listOf(room("!a", 1_000, unreadCount = 2), room("!b", 2_000, unreadCount = 1)))
        // !a è stata letta, nel frattempo !b ha ricevuto un nuovo messaggio e !c è nuova.
        val currentRooms = listOf(room("!b", 3_000, unreadCount = 2), room("!c", 4_000, unreadCount = 1))
        val pruned = pruneSeenStateAfterRead(previous, unreadStateOf(currentRooms))

        assertEquals(mapOf("!b" to SeenUnreadState(unreadCount = 1, lastTimestampMs = 2_000)), pruned)
        assertEquals(listOf("!b", "!c"), roomsWithNewActivity(currentRooms, pruned).map { it.id })
    }

    @Test
    fun resolveActionIsNoOpWhenActiveNotificationStateUnchanged() {
        val roomA = room("!a", 1_000, unreadCount = 2)
        val previous = unreadStateOf(listOf(roomA))

        val action = resolveUnreadNotificationAction(
            unreadRooms = listOf(roomA),
            previous = previous,
            hasActiveNotification = true,
        )

        assertEquals(UnreadNotificationAction.NoOp, action)
    }

    @Test
    fun pruneSeenStateHandlesEmptyCurrentAndDecreasedUnreadCount() {
        val previous = unreadStateOf(listOf(room("!a", 2_000, unreadCount = 5)))

        assertTrue(pruneSeenStateAfterRead(previous, emptyMap()).isEmpty())

        val decreased = unreadStateOf(listOf(room("!a", 2_000, unreadCount = 2)))
        assertEquals(
            mapOf("!a" to SeenUnreadState(unreadCount = 2, lastTimestampMs = 2_000)),
            pruneSeenStateAfterRead(previous, decreased),
        )
    }
}

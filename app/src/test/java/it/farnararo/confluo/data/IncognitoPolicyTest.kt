package it.farnararo.confluo.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncognitoPolicyTest {
    @Test
    fun disabledAllowsReadReceiptsAndTyping() {
        val settings = IncognitoSettings(globalEnabled = false, incognitoRoomIds = emptySet())
        assertFalse(IncognitoPolicy.isIncognito(settings, "!roomA:example.com"))
        assertTrue(IncognitoPolicy.shouldSendAutoReadReceipt(settings, "!roomA:example.com"))
        assertTrue(IncognitoPolicy.shouldSendTyping(settings, "!roomA:example.com"))
    }

    @Test
    fun globalIncognitoBlocksAllRooms() {
        val settings = IncognitoSettings(globalEnabled = true, incognitoRoomIds = emptySet())
        assertTrue(IncognitoPolicy.isIncognito(settings, "!any:example.com"))
        assertFalse(IncognitoPolicy.shouldSendAutoReadReceipt(settings, "!any:example.com"))
        assertFalse(IncognitoPolicy.shouldSendTyping(settings, "!any:example.com"))
    }

    @Test
    fun perRoomIncognitoOnlyBlocksSelectedRooms() {
        val settings = IncognitoSettings(
            globalEnabled = false,
            incognitoRoomIds = setOf("!secret:example.com"),
        )
        assertTrue(IncognitoPolicy.isIncognito(settings, "!secret:example.com"))
        assertFalse(IncognitoPolicy.shouldSendAutoReadReceipt(settings, "!secret:example.com"))
        assertFalse(IncognitoPolicy.shouldSendTyping(settings, "!secret:example.com"))

        assertFalse(IncognitoPolicy.isIncognito(settings, "!public:example.com"))
        assertTrue(IncognitoPolicy.shouldSendAutoReadReceipt(settings, "!public:example.com"))
        assertTrue(IncognitoPolicy.shouldSendTyping(settings, "!public:example.com"))
    }

    @Test
    fun mergedRoomInheritsMemberIncognitoState() {
        val settings = IncognitoSettings(
            globalEnabled = false,
            incognitoRoomIds = setOf("!wa:example.com"),
        )
        assertTrue(
            IncognitoPolicy.isIncognito(
                settings = settings,
                roomId = "merged:group-1",
                memberRoomIds = listOf("!wa:example.com", "!tg:example.com"),
            ),
        )
        assertFalse(
            IncognitoPolicy.shouldSendAutoReadReceipt(
                settings = settings,
                roomId = "merged:group-1",
                memberRoomIds = listOf("!wa:example.com", "!tg:example.com"),
            ),
        )
        assertFalse(
            IncognitoPolicy.isIncognito(
                settings = settings,
                roomId = "merged:group-2",
                memberRoomIds = listOf("!tg:example.com"),
            ),
        )
    }
}

package it.farnararo.confluo.ui

import it.farnararo.confluo.model.BridgeNetwork
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSenderVisibilityTest {

    @Test
    fun emailThreadWithSeveralCorrespondentsShowsSenders() {
        assertFalse(
            isSingleCorrespondentChat(
                isDirect = true,
                isBridgeBotRoom = false,
                network = BridgeNetwork.EMAIL,
                joinedMembersCount = 4,
                distinctOtherSenders = 2,
            ),
        )
    }

    @Test
    fun emailThreadWithSeveralCorrespondentsShowsSendersBeforeOlderMessagesLoad() {
        assertFalse(
            isSingleCorrespondentChat(
                isDirect = true,
                isBridgeBotRoom = false,
                network = BridgeNetwork.EMAIL,
                joinedMembersCount = 4,
                distinctOtherSenders = 1,
            ),
        )
    }

    @Test
    fun emailThreadWithOneCorrespondentIsSingle() {
        assertTrue(
            isSingleCorrespondentChat(
                isDirect = true,
                isBridgeBotRoom = false,
                network = BridgeNetwork.EMAIL,
                joinedMembersCount = 3,
                distinctOtherSenders = 1,
            ),
        )
    }

    @Test
    fun directWhatsAppChatStaysSingleWithSeveralSenders() {
        assertTrue(
            isSingleCorrespondentChat(
                isDirect = true,
                isBridgeBotRoom = false,
                network = BridgeNetwork.WHATSAPP,
                joinedMembersCount = 4,
                distinctOtherSenders = 2,
            ),
        )
    }

    @Test
    fun bridgeBotRoomIsAlwaysSingle() {
        assertTrue(
            isSingleCorrespondentChat(
                isDirect = false,
                isBridgeBotRoom = true,
                network = BridgeNetwork.EMAIL,
                joinedMembersCount = 2,
                distinctOtherSenders = 2,
            ),
        )
    }

    @Test
    fun largeMatrixGroupIsNotSingle() {
        assertFalse(
            isSingleCorrespondentChat(
                isDirect = false,
                isBridgeBotRoom = false,
                network = BridgeNetwork.MATRIX,
                joinedMembersCount = 4,
                distinctOtherSenders = 1,
            ),
        )
    }
}

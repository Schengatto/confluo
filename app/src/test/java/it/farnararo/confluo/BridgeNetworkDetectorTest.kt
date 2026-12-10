package it.farnararo.confluo

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.BridgeNetworkDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeNetworkDetectorTest {

    @Test
    fun detectsWhatsAppFromGhostUserId() {
        val network = BridgeNetworkDetector.detectNetwork(
            displayName = "Mario Rossi",
            topic = null,
            canonicalAlias = null,
            memberUserIds = listOf("@alice:example.org", "@whatsapp_393331234567:example.org"),
        )
        assertEquals(BridgeNetwork.WHATSAPP, network)
    }

    @Test
    fun detectsMetaMessengerFromGhostUserId() {
        val network = BridgeNetworkDetector.detectNetwork(
            displayName = "Gruppo Calcetto",
            topic = null,
            canonicalAlias = null,
            memberUserIds = listOf("@alice:example.org", "@meta_998877:example.org"),
        )
        assertEquals(BridgeNetwork.MESSENGER, network)
    }

    @Test
    fun detectsSignalTelegramDiscordSlackLinkedinGmessages() {
        assertEquals(
            BridgeNetwork.SIGNAL,
            BridgeNetworkDetector.detectNetwork("Anna", null, null, listOf("@signal_abc:example.org")),
        )
        assertEquals(
            BridgeNetwork.TELEGRAM,
            BridgeNetworkDetector.detectNetwork("Canale", null, null, listOf("@telegram_123:example.org")),
        )
        assertEquals(
            BridgeNetwork.DISCORD,
            BridgeNetworkDetector.detectNetwork("Dev", null, null, listOf("@discord_456:example.org")),
        )
        assertEquals(
            BridgeNetwork.SLACK,
            BridgeNetworkDetector.detectNetwork("General", null, null, listOf("@slack_789:example.org")),
        )
        assertEquals(
            BridgeNetwork.LINKEDIN,
            BridgeNetworkDetector.detectNetwork("Recruiter", null, null, listOf("@linkedin_111:example.org")),
        )
        assertEquals(
            BridgeNetwork.GOOGLE_MESSAGES,
            BridgeNetworkDetector.detectNetwork("+39...", null, null, listOf("@gmessages_222:example.org")),
        )
    }

    @Test
    fun detectsExtendedSocialAndAiChannels() {
        assertEquals(
            BridgeNetwork.X,
            BridgeNetworkDetector.detectNetwork("X DM", null, null, listOf("@twitter_123:example.org")),
        )
        assertEquals(
            BridgeNetwork.REDDIT,
            BridgeNetworkDetector.detectNetwork("Reddit", null, null, listOf("@reddit_abc:example.org")),
        )
        assertEquals(
            BridgeNetwork.SUBITO,
            BridgeNetworkDetector.detectNetwork("Marco — Bicicletta", null, null, listOf("@subito_buyer_42:example.org")),
        )
        assertEquals(
            BridgeNetwork.VINTED,
            BridgeNetworkDetector.detectNetwork("giulia_vintage — Giacca denim", null, null, listOf("@vinted_555:example.org")),
        )
        assertEquals(
            BridgeNetwork.AIRBNB,
            BridgeNetworkDetector.detectNetwork("Elena Rossi — Appartamento vista mare", null, null, listOf("@airbnb_888:example.org")),
        )
        assertEquals(
            BridgeNetwork.WALLAPOP,
            BridgeNetworkDetector.detectNetwork("Marco — Nintendo Switch OLED", null, null, listOf("@wallapop_peer_555:example.org")),
        )
        assertEquals(
            BridgeNetwork.CLAUDE,
            BridgeNetworkDetector.detectNetwork("Claude", null, null, listOf("@claudebot:example.org")),
        )
        assertEquals(
            BridgeNetwork.MUSE,
            BridgeNetworkDetector.detectNetwork("Muse", null, null, listOf("@musebot:example.org")),
        )
        assertEquals(
            BridgeNetwork.CHATGPT,
            BridgeNetworkDetector.detectNetwork("ChatGPT", null, null, listOf("@chatgptbot:example.org")),
        )
    }

    @Test
    fun detectsEmailFromBotAndGhostIds() {
        assertEquals(
            BridgeNetwork.EMAIL,
            BridgeNetworkDetector.detectNetwork(
                "Fattura marzo", null, null,
                listOf("@alice:example.org", "@email_mario.rossi_gmail.com:example.org"),
            ),
        )
        assertEquals(
            BridgeNetwork.EMAIL,
            BridgeNetworkDetector.detectNetwork(
                null, null, null,
                listOf("@alice:example.org", "@emailbot:example.org"),
            ),
        )
        assertTrue(
            BridgeNetworkDetector.isBridgeBotUserId("@emailbot:example.org", "example.org"),
        )
        assertEquals(
            BridgeNetwork.EMAIL,
            BridgeNetworkDetector.detectBridgeGhostNetwork("@email_anna_example.com:example.org", "example.org"),
        )
    }

    @Test
    fun emailGhostsNamedAfterOtherNetworksStayEmail() {
        listOf(
            "@email_noreply_vinted.it:s",
            "@email_messages-noreply_linkedin.com:s",
            "@email_ebay_ebay.com:s",
            "@email_noreply_discord.com:s",
            "@email_info_subito.it:s",
            "@email_feedback_slack.com:s",
        ).forEach { ghost ->
            assertEquals(
                ghost,
                BridgeNetwork.EMAIL,
                BridgeNetworkDetector.detectNetwork("Il tuo ordine", null, null, listOf("@emailbot:s", ghost)),
            )
        }
    }

    @Test
    fun emailMembersWinOverNetworkNamedSubjectAndTopic() {
        assertEquals(
            BridgeNetwork.EMAIL,
            BridgeNetworkDetector.detectNetwork(
                "WhatsApp",
                "Mario <m@linkedin.com>",
                null,
                listOf("@emailbot:s", "@email_m_x.it:s"),
            ),
        )
    }

    @Test
    fun botRoomNamedAfterNetworkKeepsThatNetwork() {
        assertEquals(
            BridgeNetwork.WHATSAPP,
            BridgeNetworkDetector.detectNetwork("WhatsApp", null, null, listOf("@alice:s", "@whatsappbot:s")),
        )
        assertEquals(
            BridgeNetwork.TELEGRAM,
            BridgeNetworkDetector.detectNetwork("Telegram", null, null, listOf("@alice:s")),
        )
    }

    @Test
    fun doesNotDetectEmailFromTopicMentioningEmail() {
        val network = BridgeNetworkDetector.detectNetwork(
            displayName = "Progetto",
            topic = "Mandami una email con il preventivo",
            canonicalAlias = null,
            memberUserIds = listOf("@alice:example.org", "@bob:example.org"),
        )
        assertEquals(BridgeNetwork.MATRIX, network)
    }

    @Test
    fun fallsBackToMatrixForNativeRooms() {
        val network = BridgeNetworkDetector.detectNetwork(
            displayName = "Casa",
            topic = "Chat privata",
            canonicalAlias = null,
            memberUserIds = listOf("@alice:example.org", "@agent:example.org"),
        )
        assertEquals(BridgeNetwork.MATRIX, network)
    }

    @Test
    fun identifiesBridgeBotRoomsWithoutHidingAiBots() {
        assertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "WhatsApp bridge bot",
                memberUserIds = listOf("@alice:example.org", "@whatsappbot:example.org"),
            ),
        )
        assertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Mario Rossi",
                memberUserIds = listOf("@alice:example.org", "@whatsapp_39333:example.org"),
            ),
        )
        assertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Claude Duet",
                memberUserIds = listOf("@alice:example.org", "@claudebot:example.org"),
            ),
        )
        assertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Subito.it",
                memberUserIds = listOf("@alice:example.org", "@subitobot:example.org"),
            ),
        )
        assertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Marco — Bicicletta",
                memberUserIds = listOf("@alice:example.org", "@subito_buyer_42:example.org"),
            ),
        )
        assertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Vinted",
                memberUserIds = listOf("@alice:example.org", "@vintedbot:example.org"),
            ),
        )
        assertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "giulia_vintage — Giacca denim",
                memberUserIds = listOf("@alice:example.org", "@vinted_555:example.org"),
            ),
        )
        assertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Airbnb",
                memberUserIds = listOf("@alice:example.org", "@airbnbbot:example.org"),
            ),
        )
        assertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Elena Rossi — Appartamento vista mare",
                memberUserIds = listOf("@alice:example.org", "@airbnb_888:example.org"),
            ),
        )
        assertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Wallapop",
                memberUserIds = listOf("@alice:example.org", "@wallapopbot:example.org"),
            ),
        )
        assertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Marco — Nintendo Switch OLED",
                memberUserIds = listOf("@alice:example.org", "@wallapop_peer_555:example.org"),
            ),
        )
        assertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "WhatsApp",
                memberUserIds = emptyList(),
            ),
        )
        assertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "X",
                memberUserIds = emptyList(),
            ),
        )
        assertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Chat sconosciuta",
                memberUserIds = emptyList(),
                lastMessage = "This is not your management room",
            ),
        )
        assertEquals(
            BridgeNetwork.X,
            BridgeNetworkDetector.detectNetwork("X", null, null, emptyList()),
        )
        assertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "Joseph Schito",
                memberUserIds = listOf("@telegrambot:example.org", "@telegram_352706140:example.org"),
                isDirect = true,
                joinedMembersCount = 4,
            ),
        )
        assertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName = "YouRec beta",
                memberUserIds = listOf("@telegrambot:example.org"),
                isDirect = false,
                joinedMembersCount = 102,
            ),
        )
    }
}

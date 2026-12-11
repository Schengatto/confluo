package it.farnararo.confluo.ui

import it.farnararo.confluo.model.BridgeNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgePromptParserTest {

    @Test
    fun `parses whatsapp pairing code cleanly`() {
        val prompt = BridgePromptParser.parse(
            BridgeNetwork.WHATSAPP,
            "Enter the following pairing code on your phone: ABCD-1234",
        )
        assertTrue(prompt is SourceWizardPrompt.PairingCode)
        assertEquals("ABCD-1234", (prompt as SourceWizardPrompt.PairingCode).code)
    }

    @Test
    fun `parses phone number prompt`() {
        val prompt = BridgePromptParser.parse(
            BridgeNetwork.WHATSAPP,
            "Please enter your phone number in international format.",
        )
        assertTrue(prompt is SourceWizardPrompt.PhoneInput)
    }

    @Test
    fun `parses telegram verification code prompt`() {
        val prompt = BridgePromptParser.parse(
            BridgeNetwork.TELEGRAM,
            "Please enter the login code sent to your Telegram app.",
        )
        assertTrue(prompt is SourceWizardPrompt.VerificationCode)
    }

    @Test
    fun `parses 2fa password prompt`() {
        val prompt = BridgePromptParser.parse(
            BridgeNetwork.TELEGRAM,
            "Please enter your two-factor authentication password.",
        )
        assertTrue(prompt is SourceWizardPrompt.Password)
        assertTrue((prompt as SourceWizardPrompt.Password).isTwoFactor)
    }

    @Test
    fun `parses linkedin cookie prompt as web login`() {
        val prompt = BridgePromptParser.parse(
            BridgeNetwork.LINKEDIN,
            "Please send your cookies as JSON (including li_at and JSESSIONID).",
        )
        assertTrue(prompt is SourceWizardPrompt.WebLogin)
    }

    @Test
    fun `parses ebay oauth url as web login`() {
        val prompt = BridgePromptParser.parse(
            BridgeNetwork.EBAY,
            "Login URL: https://auth.ebay.com/oauth2/authorize?client_id=abc&response_type=code",
        )
        assertTrue(prompt is SourceWizardPrompt.WebLogin)
        assertEquals(
            "https://auth.ebay.com/oauth2/authorize?client_id=abc&response_type=code",
            (prompt as SourceWizardPrompt.WebLogin).authorizeUrl,
        )
    }

    @Test
    fun `immediate start command skips chooser for single-method sources`() {
        assertNull(BridgePromptParser.immediateStartCommand(BridgeNetwork.WHATSAPP))
        assertEquals("login cookies", BridgePromptParser.immediateStartCommand(BridgeNetwork.LINKEDIN))
        assertEquals("login", BridgePromptParser.immediateStartCommand(BridgeNetwork.SUBITO))
        assertEquals("login", BridgePromptParser.immediateStartCommand(BridgeNetwork.MESSENGER))
    }

    @Test
    fun `extracts connected account label without raw english boilerplate`() {
        assertEquals("+393331234567", BridgePromptParser.extractConnectedAccountLabel("Successfully logged in as +393331234567!"))
        assertNull(BridgePromptParser.extractConnectedAccountLabel("Successfully logged in!"))
    }
}

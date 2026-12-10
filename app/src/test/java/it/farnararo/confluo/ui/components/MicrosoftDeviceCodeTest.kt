package it.farnararo.confluo.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MicrosoftDeviceCodeTest {

    private val deviceCodeMessage =
        "Accesso Microsoft: apri https://microsoft.com/devicelogin e inserisci il codice `ABCD-1234`. " +
            "Il codice scade tra 15 minuti."

    @Test
    fun parsesDeviceCodeMessage() {
        assertEquals(
            MicrosoftDeviceCode("https://microsoft.com/devicelogin", "ABCD-1234"),
            parseMicrosoftDeviceCode(deviceCodeMessage),
        )
    }

    @Test
    fun parsesOnlyTheLastParagraph() {
        assertEquals(
            MicrosoftDeviceCode("https://microsoft.com/devicelogin", "ABCD-1234"),
            parseMicrosoftDeviceCode("Login Email fallito: vecchio errore\n\n$deviceCodeMessage"),
        )
        assertNull(parseMicrosoftDeviceCode("$deviceCodeMessage\n\nLogin Email fallito: codice scaduto"))
    }

    @Test
    fun ignoresOtherBotMessages() {
        assertNull(parseMicrosoftDeviceCode(null))
        assertNull(parseMicrosoftDeviceCode(""))
        assertNull(parseMicrosoftDeviceCode("Successfully logged in as `mario@hotmail.it`."))
        assertNull(parseMicrosoftDeviceCode("Login Email fallito: access_denied"))
    }

    private fun messageWithUrl(url: String) =
        "Accesso Microsoft: apri $url e inserisci il codice `ABCD-1234`. Il codice scade tra 15 minuti."

    @Test
    fun rejectsUntrustedOrInsecureUrls() {
        listOf(
            "http://evil.example",
            "http://microsoft.com/devicelogin",
            "https://microsoft.com@evil.example",
            "https://evilmicrosoft.com",
            "https://microsoft.com.evil.example/devicelogin",
            "https://exa mple.com",
        ).forEach { url ->
            assertNull(url, parseMicrosoftDeviceCode(messageWithUrl(url)))
        }
    }

    @Test
    fun acceptsMicrosoftSignInHosts() {
        listOf(
            "https://login.microsoft.com/device",
            "https://www.microsoft.com/link",
            "https://login.live.com/oauth20_remoteconnect.srf",
            "https://login.microsoftonline.com/common/oauth2/deviceauth",
        ).forEach { url ->
            assertEquals(url, parseMicrosoftDeviceCode(messageWithUrl(url))?.verificationUrl)
        }
    }

    @Test
    fun rejectsMessageWithoutBackticks() {
        assertNull(
            parseMicrosoftDeviceCode(
                "Accesso Microsoft: apri https://microsoft.com/devicelogin e inserisci il codice ABCD-1234. Il codice scade tra 15 minuti.",
            ),
        )
    }
}

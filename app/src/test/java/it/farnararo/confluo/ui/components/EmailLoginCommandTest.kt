package it.farnararo.confluo.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailLoginCommandTest {

    @Test
    fun buildsMinimalCommand() {
        assertEquals(
            """login {"email":"mario@gmail.com","password":"abcd efgh"}""",
            buildEmailLoginCommand(" mario@gmail.com ", "abcd efgh", "  ", null, null),
        )
    }

    @Test
    fun includesCustomServers() {
        assertEquals(
            """login {"email":"a@b.it","password":"pw","imap_host":"imap.b.it","smtp_host":"smtp.b.it","smtp_port":465}""",
            buildEmailLoginCommand("a@b.it", "pw", "imap.b.it", " smtp.b.it ", 465),
        )
    }

    @Test
    fun escapesQuotesAndBackslashesInPassword() {
        assertEquals(
            """login {"email":"a@b.it","password":"p\"w\\x\ny"}""",
            buildEmailLoginCommand("a@b.it", "p\"w\\x\ny", null, null, null),
        )
    }

    @Test
    fun sendsSmtpPortOnlyWhenChosen() {
        assertFalse(buildEmailLoginCommand("a@b.it", "pw", null, null, null).contains("smtp_port"))
        assertTrue(buildEmailLoginCommand("a@b.it", "pw", null, null, 587).contains(""""smtp_port":587"""))
    }

    @Test
    fun validatesEmailAndPassword() {
        assertTrue(isEmailLoginInputValid("mario@gmail.com", "secret"))
        assertFalse(isEmailLoginInputValid("mario", "secret"))
        assertFalse(isEmailLoginInputValid("@gmail.com", "secret"))
        assertFalse(isEmailLoginInputValid("mario@gmail.com", "  "))
    }

    @Test
    fun acceptsPlausibleAddresses() {
        assertTrue(isEmailLoginInputValid(" mario.rossi+news@mail.example.co.uk ", "pw"))
        assertTrue(isEmailLoginInputValid("a@b.it", "pw"))
    }

    @Test
    fun rejectsMalformedAddresses() {
        listOf(
            "mario@",
            "mario@@gmail.com",
            "ma@rio@gmail.com",
            "mario rossi@gmail.com",
            "mario@gmail com",
            "mario@localhost",
            "mario@.gmail.com",
            "mario@gmail.",
        ).forEach { address ->
            assertFalse(address, isEmailLoginInputValid(address, "pw"))
        }
    }

    @Test
    fun escapesControlCharacters() {
        assertEquals(
            """login {"email":"a@b.it","password":"a\u0001b"}""",
            buildEmailLoginCommand("a@b.it", "a\u0001b", null, null, null),
        )
    }

    @Test
    fun keepsNonAsciiPasswordAsIs() {
        assertEquals(
            """login {"email":"a@b.it","password":"pàss"}""",
            buildEmailLoginCommand("a@b.it", "pàss", null, null, null),
        )
    }

    @Test
    fun buildsMicrosoftCommand() {
        assertEquals(
            """login {"email":"mario@hotmail.it","provider":"microsoft"}""",
            buildMicrosoftEmailLoginCommand(" mario@hotmail.it "),
        )
    }

    @Test
    fun escapesMicrosoftEmail() {
        assertEquals(
            """login {"email":"a\"b@c.it","provider":"microsoft"}""",
            buildMicrosoftEmailLoginCommand("a\"b@c.it"),
        )
    }

    @Test
    fun validatesMicrosoftEmailWithoutPassword() {
        assertTrue(isMicrosoftEmailLoginInputValid(" mario@outlook.com "))
        assertFalse(isMicrosoftEmailLoginInputValid("mario"))
        assertFalse(isMicrosoftEmailLoginInputValid("mario@localhost"))
        assertFalse(isMicrosoftEmailLoginInputValid(""))
    }

    @Test
    fun keepsLeadingAndTrailingSpacesInPassword() {
        assertEquals(
            """login {"email":"a@b.it","password":"  pw  "}""",
            buildEmailLoginCommand("a@b.it", "  pw  ", null, null, null),
        )
    }

    @Test
    fun loginHelpIsNotAnError() {
        val loginHelp = "Invia le credenziali della casella email (usa una password per app, non quella " +
            "dell'account; Outlook/Microsoft 365 non e' supportato):\n- `login <email> <password per app>`"
        assertNull(emailLoginErrorMessage(loginHelp))
        assertNull(emailLoginErrorMessage(null))
    }

    @Test
    fun loginFailureReplyIsAnError() {
        val failure = "Login Email fallito: Accesso IMAP rifiutato: AUTHENTICATIONFAILED"
        assertEquals(failure, emailLoginErrorMessage(failure))
    }
}

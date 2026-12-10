package it.farnararo.confluo.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun keepsLeadingAndTrailingSpacesInPassword() {
        assertEquals(
            """login {"email":"a@b.it","password":"  pw  "}""",
            buildEmailLoginCommand("a@b.it", "  pw  ", null, null, null),
        )
    }
}

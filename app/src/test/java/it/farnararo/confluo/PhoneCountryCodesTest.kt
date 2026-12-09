package it.farnararo.confluo

import it.farnararo.confluo.model.PhoneCountryCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCountryCodesTest {

    @Test
    fun `detects phone prompts and ignores verification code prompts`() {
        assertTrue(PhoneCountryCodes.isPhoneNumberPrompt("Please enter your phone number in E.164 format"))
        assertTrue(PhoneCountryCodes.isPhoneNumberPrompt("Enter your phone number"))
        assertTrue(PhoneCountryCodes.isPhoneNumberPrompt("Please enter your Phone number\nInclude the country code with +"))
        assertFalse(PhoneCountryCodes.isPhoneNumberPrompt("Please enter the verification code you received"))
        assertFalse(PhoneCountryCodes.isPhoneNumberPrompt("Your pairing code is: ABCD-1234"))
        assertFalse(
            PhoneCountryCodes.isPhoneNumberPrompt(
                "Please enter your Code\nThe code was sent to the Telegram app on your phone",
            ),
        )
        assertTrue(
            PhoneCountryCodes.isVerificationCodePrompt(
                "Please enter your Code\nThe code was sent to the Telegram app on your phone",
            ),
        )
        assertTrue(PhoneCountryCodes.isPasswordPrompt("Please enter your 2FA password"))
        assertFalse(PhoneCountryCodes.isPhoneNumberPrompt("Please enter your 2FA password"))
    }

    @Test
    fun `composes phone number without duplicating prefix`() {
        assertEquals("+393331234567", PhoneCountryCodes.composePhoneNumber("+39", "333 123 4567"))
        assertEquals("+393331234567", PhoneCountryCodes.composePhoneNumber("+39", "+39 333 123 4567"))
        assertEquals("+447911123456", PhoneCountryCodes.composePhoneNumber("+39", "0044 7911 123456"))
    }

    @Test
    fun `resolves iso country codes and flag emoji`() {
        val it = PhoneCountryCodes.countryForIso("it")
        assertEquals("+39", it?.dialCode)
        assertEquals("🇮🇹", it?.flag)
    }
}

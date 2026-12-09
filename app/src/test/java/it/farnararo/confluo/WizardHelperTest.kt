package it.farnararo.confluo

import it.farnararo.confluo.ui.extractCancelCommand
import it.farnararo.confluo.ui.isOngoingLoginMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WizardHelperTest {

    @Test
    fun `detects ongoing login messages across bridges`() {
        assertTrue(isOngoingLoginMessage("you already have an ongoing login. you can use `!tg cancel` to cancel it."))
        assertTrue(isOngoingLoginMessage("you already have a login in progress"))
        assertFalse(isOngoingLoginMessage("ongoing login cancelled"))
    }

    @Test
    fun `extracts explicit cancel command or falls back to cancel`() {
        assertEquals(
            "!tg cancel",
            extractCancelCommand("You already have an ongoing login. You can use `!tg cancel` to cancel it."),
        )
        assertEquals(
            "cancel",
            extractCancelCommand("You already have a login in progress."),
        )
    }
}

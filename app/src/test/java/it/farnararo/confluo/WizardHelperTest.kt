package it.farnararo.confluo

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.ui.canResendAfterSetManagement
import it.farnararo.confluo.ui.describeWizardCommand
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

    @Test
    fun `wizard command description never contains arguments`() {
        val secretCmd = "login cookies {\"li_at\":\"secret-token\"}"
        val described = describeWizardCommand(secretCmd)
        assertEquals("'login' (length=${secretCmd.length})", described)
        assertFalse(described.contains("secret"))
        assertEquals("'!wa login' (length=20)", describeWizardCommand("!wa login +393331234"))
    }

    @Test
    fun emailLoginIsNeverResentAfterTimeout() {
        assertFalse(canResendAfterSetManagement(BridgeNetwork.EMAIL, """login {"email":"a@b.it","password":"pw"}"""))
    }

    @Test
    fun otherCommandsAreStillResentAfterTimeout() {
        assertTrue(canResendAfterSetManagement(BridgeNetwork.EMAIL, "logout"))
        assertTrue(canResendAfterSetManagement(BridgeNetwork.WHATSAPP, "login qr"))
        assertFalse(canResendAfterSetManagement(BridgeNetwork.WHATSAPP, "!wa login"))
    }
}

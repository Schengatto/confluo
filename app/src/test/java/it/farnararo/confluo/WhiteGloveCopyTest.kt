package it.farnararo.confluo

import it.farnararo.confluo.ui.WhiteGloveCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiteGloveCopyTest {

    @Test
    fun `humanizes invalid credentials errors`() {
        val msg = WhiteGloveCopy.humanizeLoginError("Matrix error M_FORBIDDEN: Invalid username or password")
        assertTrue(msg.contains("Username o password non validi"))
    }

    @Test
    fun `humanizes unreachable host errors`() {
        val msg = WhiteGloveCopy.humanizeLoginError("java.net.UnknownHostException: Unable to resolve host \"chat.example.it\"")
        assertTrue(msg.contains("Impossibile raggiungere il server"))
    }

    @Test
    fun `humanizes timeout and ssl errors`() {
        assertTrue(WhiteGloveCopy.humanizeLoginError("SocketTimeoutException: timed out").contains("troppo tempo"))
        assertTrue(WhiteGloveCopy.humanizeLoginError("SSLHandshakeException: CertPathValidatorException").contains("certificato HTTPS"))
    }

    @Test
    fun `humanizes blank error with fallback`() {
        assertEquals("Accesso non riuscito. Riprova tra poco.", WhiteGloveCopy.humanizeLoginError("  "))
        assertEquals("Accesso non riuscito. Riprova tra poco.", WhiteGloveCopy.humanizeLoginError(null))
    }

    @Test
    fun `humanizes verification and recovery states`() {
        assertEquals("Dispositivo verificato", WhiteGloveCopy.humanizeVerificationState("VERIFIED"))
        assertEquals("Da verificare", WhiteGloveCopy.humanizeVerificationState("UNVERIFIED"))
        assertEquals("Backup attivo", WhiteGloveCopy.humanizeRecoveryState("ENABLED"))
        assertEquals("Backup incompleto", WhiteGloveCopy.humanizeRecoveryState("INCOMPLETE"))
        assertEquals("Backup non configurato", WhiteGloveCopy.humanizeRecoveryState("DISABLED"))
    }
}

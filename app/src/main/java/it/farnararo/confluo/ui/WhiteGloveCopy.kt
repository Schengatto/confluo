package it.farnararo.confluo.ui

/**
 * Converte errori tecnici Matrix/rete e stati interni in messaggi chiari per l'utente.
 */
object WhiteGloveCopy {

    fun humanizeLoginError(rawMessage: String?): String {
        val msg = rawMessage?.trim().orEmpty()
        if (msg.isEmpty()) return "Accesso non riuscito. Riprova tra poco."
        val lower = msg.lowercase()

        return when {
            "m_forbidden" in lower ||
                "invalid username" in lower ||
                "invalid password" in lower ||
                "401" in lower ||
                "403" in lower ->
                "Username o password non validi. Controlla i dati e riprova."

            "m_user_deactivated" in lower ->
                "Questo account è stato disattivato dall'amministratore."

            "m_limit_exceeded" in lower || "429" in lower || "too many requests" in lower ->
                "Troppi tentativi ravvicinati. Attendi qualche secondo e riprova."

            "unknownhostexception" in lower ||
                "unable to resolve host" in lower ||
                "connectexception" in lower ||
                "failed to connect" in lower ||
                "well-known" in lower ||
                "dns" in lower ->
                "Impossibile raggiungere il server. Verifica l'indirizzo (es. chat.tuodominio.it) e la connessione."

            "timeout" in lower || "timed out" in lower ->
                "Il server sta impiegando troppo tempo a rispondere. Riprova tra poco."

            "ssl" in lower || "cert" in lower || "handshake" in lower || "trust" in lower ->
                "Connessione sicura non riuscita: verifica il certificato HTTPS del server."

            else -> msg
        }
    }

    fun humanizeVerificationState(state: String): String = when (state.uppercase()) {
        "VERIFIED" -> "Dispositivo verificato"
        "UNVERIFIED" -> "Da verificare"
        "UNKNOWN" -> "In attesa di verifica"
        else -> state
    }

    fun humanizeRecoveryState(state: String): String = when (state.uppercase()) {
        "ENABLED" -> "Backup attivo"
        "DISABLED" -> "Backup non configurato"
        "INCOMPLETE" -> "Backup incompleto"
        "UNKNOWN" -> "Stato non disponibile"
        else -> state
    }
}

package it.farnararo.confluo.ui

import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.PhoneCountryCodes

/**
 * Structured, user-facing interpretation of a backend bridge prompt.
 * Keeps all underlying Matrix/Mautrix bot mechanics completely invisible to the user.
 */
sealed interface SourceWizardPrompt {
    data class PairingCode(
        val code: String,
        val instruction: String,
    ) : SourceWizardPrompt

    data class PhoneInput(
        val instruction: String,
    ) : SourceWizardPrompt

    data class VerificationCode(
        val instruction: String,
        val fieldLabel: String,
    ) : SourceWizardPrompt

    data class EmailOrUsername(
        val instruction: String,
    ) : SourceWizardPrompt

    data class Password(
        val instruction: String,
        val isTwoFactor: Boolean,
    ) : SourceWizardPrompt

    data object BrowserFallbackChoice : SourceWizardPrompt

    data class MessengerFlowChoice(
        val options: List<String>,
    ) : SourceWizardPrompt

    data class WebLogin(
        val authorizeUrl: String? = null,
        val preferMessengerDomain: Boolean = false,
    ) : SourceWizardPrompt

    data class GenericInput(
        val instruction: String,
        val fieldLabel: String,
    ) : SourceWizardPrompt
}

object BridgePromptParser {
    private val PAIRING_CODE_HYPHEN_REGEX = Regex("""\b([A-Z0-9]{4}-[A-Z0-9]{4})\b""")
    private val PAIRING_CODE_LABEL_REGEX =
        Regex("""(?i)(?:pairing\s+code|code|codice)\s*(?:is|:)\s*`?([A-Za-z0-9-]{6,16})`?""")
    private val BACKTICK_CODE_REGEX = Regex("""`([A-Za-z0-9_-]{6,32})`""")
    private val IGNORED_COMMAND_TOKENS =
        setOf("login", "login-qr", "login_qr", "cancel", "logout", "list-logins")
    private val EBAY_AUTH_URL_REGEX =
        Regex("""https://auth(?:\.sandbox)?\.ebay\.com/oauth2/authorize\?\S+""")
    private val LOGGED_IN_AS_REGEX =
        Regex("""(?i)logged in as\s+([^\n\r(]+)""")

    val MULTI_METHOD_NETWORKS: Set<BridgeNetwork> = setOf(
        BridgeNetwork.WHATSAPP,
        BridgeNetwork.TELEGRAM,
        BridgeNetwork.SIGNAL,
        BridgeNetwork.GOOGLE_MESSAGES,
        BridgeNetwork.INSTAGRAM,
    )

    val WEB_LOGIN_NETWORKS: Set<BridgeNetwork> = setOf(
        BridgeNetwork.LINKEDIN,
        BridgeNetwork.MESSENGER,
        BridgeNetwork.EBAY,
        BridgeNetwork.SUBITO,
        BridgeNetwork.VINTED,
        BridgeNetwork.AIRBNB,
        BridgeNetwork.WALLAPOP,
    )

    /**
     * Returns the immediate login command for single-method sources so tapping "Collega"
     * starts the flow right away without an extra redundant chooser dialog.
     */
    fun immediateStartCommand(network: BridgeNetwork): String? = when (network) {
        in MULTI_METHOD_NETWORKS -> null
        BridgeNetwork.LINKEDIN -> "login cookies"
        else -> "login"
    }

    fun extractPairingCode(message: String): String? {
        if (message.isBlank()) return null
        PAIRING_CODE_HYPHEN_REGEX.find(message)?.groupValues?.getOrNull(1)?.let { return it }
        PAIRING_CODE_LABEL_REGEX.find(message)?.groupValues?.getOrNull(1)?.let { candidate ->
            if (candidate.lowercase() !in IGNORED_COMMAND_TOKENS) return candidate
        }
        BACKTICK_CODE_REGEX.find(message)?.groupValues?.getOrNull(1)?.let { candidate ->
            if (candidate.lowercase() !in IGNORED_COMMAND_TOKENS && !candidate.startsWith("!")) {
                return candidate
            }
        }
        return null
    }

    fun extractConnectedAccountLabel(message: String?): String? {
        if (message.isNullOrBlank()) return null
        val match = LOGGED_IN_AS_REGEX.find(message)?.groupValues?.getOrNull(1)?.trim()
            ?.trimEnd('.', '!', ',', ';')
            ?.takeIf { it.isNotBlank() && it.length <= 64 && !it.startsWith("@") }
        return match
    }

    fun parse(network: BridgeNetwork, rawBotMessage: String): SourceWizardPrompt {
        val text = rawBotMessage.trim()
        val lower = text.lowercase()

        if (lower.contains("continue in browser")) {
            return SourceWizardPrompt.BrowserFallbackChoice
        }

        if (network == BridgeNetwork.MESSENGER && lower.contains("specify a login flow")) {
            val options = listOf("facebook", "messenger").filter { lower.contains(it) }
            if (options.isNotEmpty()) {
                return SourceWizardPrompt.MessengerFlowChoice(options)
            }
        }

        val ebayAuthUrl = if (network == BridgeNetwork.EBAY) {
            EBAY_AUTH_URL_REGEX.find(text)?.value?.trimEnd('.', ',', ';', ')', ']')
        } else {
            null
        }
        if (ebayAuthUrl != null) {
            return SourceWizardPrompt.WebLogin(authorizeUrl = ebayAuthUrl)
        }

        val isCookiePrompt = !lower.contains("specify a login flow") && (
            lower.contains("cookie") ||
                lower.contains("li_at") ||
                lower.contains("jsessionid") ||
                lower.contains("curl") ||
                lower.contains("json")
            )
        if (isCookiePrompt && network in WEB_LOGIN_NETWORKS) {
            return SourceWizardPrompt.WebLogin(
                preferMessengerDomain = lower.contains("messenger.com"),
            )
        }

        val pairingCode = extractPairingCode(text)
        if (pairingCode != null) {
            val instruction = when (network) {
                BridgeNetwork.WHATSAPP ->
                    "Apri WhatsApp sul telefono → Dispositivi collegati → Collega un dispositivo → tocca «Collega con numero di telefono» e inserisci questo codice."
                BridgeNetwork.SIGNAL ->
                    "Apri Signal sul telefono → Impostazioni → Dispositivi collegati e inserisci questo codice."
                else ->
                    "Apri ${network.displayName} sul telefono e inserisci questo codice per completare il collegamento."
            }
            return SourceWizardPrompt.PairingCode(code = pairingCode, instruction = instruction)
        }

        if (!isCookiePrompt && (lower.contains("email") || lower.contains("username"))) {
            return SourceWizardPrompt.EmailOrUsername(
                instruction = "Inserisci l'email o il nome utente del tuo account ${network.displayName}.",
            )
        }

        if (!isCookiePrompt && PhoneCountryCodes.isPhoneNumberPrompt(text)) {
            return SourceWizardPrompt.PhoneInput(
                instruction = "Inserisci il numero di telefono associato al tuo account ${network.displayName}.",
            )
        }

        if (!isCookiePrompt && PhoneCountryCodes.isPasswordPrompt(text)) {
            val is2fa = lower.contains("2fa") || lower.contains("two-factor")
            val instruction = if (is2fa) {
                "Inserisci la password di verifica in due passaggi (2FA) del tuo account ${network.displayName}."
            } else {
                "Inserisci la password del tuo account ${network.displayName}."
            }
            return SourceWizardPrompt.Password(instruction = instruction, isTwoFactor = is2fa)
        }

        if (!isCookiePrompt && PhoneCountryCodes.isVerificationCodePrompt(text)) {
            val instruction = if (network == BridgeNetwork.TELEGRAM) {
                "Apri Telegram sul telefono: troverai un messaggio di servizio con il codice di accesso. Inseriscilo qui sotto."
            } else {
                "Inserisci il codice di verifica che hai ricevuto da ${network.displayName}."
            }
            val label = if (network == BridgeNetwork.TELEGRAM) {
                "Codice Telegram"
            } else {
                "Codice di verifica"
            }
            return SourceWizardPrompt.VerificationCode(
                instruction = instruction,
                fieldLabel = label,
            )
        }

        if (network == BridgeNetwork.LINKEDIN || network == BridgeNetwork.MESSENGER) {
            return SourceWizardPrompt.WebLogin(
                preferMessengerDomain = lower.contains("messenger.com"),
            )
        }

        return SourceWizardPrompt.GenericInput(
            instruction = "Inserisci il dato richiesto per completare l'accesso a ${network.displayName}.",
            fieldLabel = "Codice o token di accesso",
        )
    }
}

package it.farnararo.confluo.ui.components

internal val EMAIL_SMTP_PORTS = listOf(465, 587)

private val EMAIL_LOGIN_FAILURE_REPLY = Regex("""^\s*login\s+email\s+fallito\b""", RegexOption.IGNORE_CASE)

internal fun emailLoginErrorMessage(botMessage: String?): String? =
    botMessage?.takeIf { EMAIL_LOGIN_FAILURE_REPLY.containsMatchIn(it) }

internal fun isEmailLoginInputValid(email: String, password: String): Boolean =
    isPlausibleEmailAddress(email.trim()) && password.isNotBlank()

internal fun isMicrosoftEmailLoginInputValid(email: String): Boolean =
    isPlausibleEmailAddress(email.trim())

internal fun buildMicrosoftEmailLoginCommand(email: String): String =
    """login {"email":${jsonString(email.trim())},"provider":"microsoft"}"""

private fun isPlausibleEmailAddress(address: String): Boolean {
    if (address.count { it == '@' } != 1 || address.any { it.isWhitespace() }) return false
    val localPart = address.substringBefore('@')
    val domain = address.substringAfter('@')
    return localPart.isNotEmpty() && domain.contains('.') && !domain.startsWith('.') && !domain.endsWith('.')
}

internal fun buildEmailLoginCommand(
    email: String,
    password: String,
    imapHost: String?,
    smtpHost: String?,
    smtpPort: Int?,
): String {
    val fields = buildList {
        add("email" to jsonString(email.trim()))
        add("password" to jsonString(password))
        imapHost?.trim()?.takeIf { it.isNotEmpty() }?.let { add("imap_host" to jsonString(it)) }
        smtpHost?.trim()?.takeIf { it.isNotEmpty() }?.let { add("smtp_host" to jsonString(it)) }
        smtpPort?.let { add("smtp_port" to it.toString()) }
    }
    return "login " + fields.joinToString(prefix = "{", postfix = "}", separator = ",") { (key, value) ->
        "${jsonString(key)}:$value"
    }
}

private fun jsonString(value: String): String = buildString(value.length + 2) {
    append('"')
    value.forEach { char ->
        when {
            char == '"' -> append("\\\"")
            char == '\\' -> append("\\\\")
            char == '\n' -> append("\\n")
            char == '\r' -> append("\\r")
            char == '\t' -> append("\\t")
            char < ' ' -> append("\\u%04x".format(char.code))
            else -> append(char)
        }
    }
    append('"')
}

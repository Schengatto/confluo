package it.farnararo.confluo.ui

import it.farnararo.confluo.model.BridgeNetwork

internal const val DEFAULT_WIZARD_REPLY_TIMEOUT_MILLIS = 12_000L
internal const val EMAIL_LOGIN_REPLY_TIMEOUT_MILLIS = 60_000L

internal fun canResendAfterSetManagement(network: BridgeNetwork, pendingCommand: String): Boolean {
    if (pendingCommand.startsWith("!")) return false
    return !isEmailLogin(network, pendingCommand)
}

internal fun wizardReplyTimeoutMillis(network: BridgeNetwork?, pendingCommand: String?): Long {
    if (network == null || pendingCommand == null) return DEFAULT_WIZARD_REPLY_TIMEOUT_MILLIS
    if (isEmailLogin(network, pendingCommand)) return EMAIL_LOGIN_REPLY_TIMEOUT_MILLIS
    return DEFAULT_WIZARD_REPLY_TIMEOUT_MILLIS
}

private fun isEmailLogin(network: BridgeNetwork, command: String): Boolean =
    network == BridgeNetwork.EMAIL && command.startsWith("login ", ignoreCase = true)

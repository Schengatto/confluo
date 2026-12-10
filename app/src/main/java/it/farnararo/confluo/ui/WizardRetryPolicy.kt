package it.farnararo.confluo.ui

import it.farnararo.confluo.model.BridgeNetwork

internal fun canResendAfterSetManagement(network: BridgeNetwork, pendingCommand: String): Boolean {
    if (pendingCommand.startsWith("!")) return false
    return !(network == BridgeNetwork.EMAIL && pendingCommand.startsWith("login ", ignoreCase = true))
}

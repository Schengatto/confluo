package it.farnararo.confluo.ui

import it.farnararo.confluo.model.BridgeNetwork

internal fun isSingleCorrespondentChat(
    isDirect: Boolean,
    isBridgeBotRoom: Boolean,
    network: BridgeNetwork,
    joinedMembersCount: Int,
    distinctOtherSenders: Int,
): Boolean {
    if (isBridgeBotRoom) return true
    if (network == BridgeNetwork.EMAIL) return joinedMembersCount <= 3 && distinctOtherSenders <= 1
    return isDirect ||
        (joinedMembersCount <= 3 && distinctOtherSenders <= 1) ||
        (network != BridgeNetwork.MATRIX && joinedMembersCount <= 4 && distinctOtherSenders <= 1)
}

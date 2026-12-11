package it.farnararo.confluo.data

import it.farnararo.confluo.model.BridgeNetwork
import org.junit.Assert.assertEquals
import org.junit.Test

class OwnBridgeGhostDetectionTest {

    private val sharedCorrespondent = "@email_marta_example.org:example.org"

    private val emailGroupThreads = listOf(
        setOf(sharedCorrespondent, "@email_luca_example.org:example.org"),
        setOf(sharedCorrespondent, "@email_anna_example.org:example.org"),
    )

    @Test
    fun emailGhostLeadingSeveralThreadsIsNotTakenAsOwnGhost() {
        val detected = findOwnBridgeGhostIds(mapOf(BridgeNetwork.EMAIL to emailGroupThreads))

        assertEquals(emptySet<String>(), detected)
    }

    @Test
    fun otherNetworksStillDetectOwnGhostAlongsideEmail() {
        val ownVintedGhost = "@vinted_100:example.org"
        val detected = findOwnBridgeGhostIds(
            mapOf(
                BridgeNetwork.EMAIL to emailGroupThreads,
                BridgeNetwork.VINTED to listOf(
                    setOf(ownVintedGhost, "@vinted_200:example.org"),
                    setOf(ownVintedGhost, "@vinted_300:example.org"),
                ),
            ),
        )

        assertEquals(setOf(ownVintedGhost), detected)
    }
}

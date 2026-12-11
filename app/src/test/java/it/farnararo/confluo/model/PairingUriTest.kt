package it.farnararo.confluo.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingUriTest {
    @Test
    fun roundtripAndExpiry() {
        val uri = PairingUri.build(
            homeserver = "https://u-123.relay.confluo.app/",
            username = "lorenzo",
            loginToken = "tok_xyz",
            pushUrl = "https://u-123.relay.confluo.app/_confluo/push/",
            ttlSeconds = 300L,
            nowEpochSec = 1_700_000_000L,
        )
        assertTrue(uri.startsWith("confluo://pair?"))

        val parsed = PairingUri.parse(uri, nowEpochSec = 1_700_000_100L).getOrThrow()
        assertEquals("https://u-123.relay.confluo.app", parsed.homeserver)
        assertEquals("lorenzo", parsed.username)
        assertEquals("tok_xyz", parsed.loginToken)
        assertEquals("https://u-123.relay.confluo.app/_confluo/push", parsed.pushUrl)

        val expired = PairingUri.parse(uri, nowEpochSec = 1_700_000_500L)
        assertTrue(expired.isFailure)
    }

    @Test
    fun rejectsInsecureHomeserver() {
        val bad = PairingUri.parse("confluo://pair?v=1&hs=http%3A%2F%2Fevil.example.com&u=lorenzo")
        assertTrue(bad.isFailure)
    }
}

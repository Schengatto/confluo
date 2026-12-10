package it.farnararo.confluo.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class WebViewHostPolicyTest {

    @Test
    fun ebayHostsMatchOnlyRealMarketplaces() {
        assertTrue(isEbayHost("www.ebay.it"))
        assertTrue(isEbayHost("ebay.it"))
        assertTrue(isEbayHost("signin.ebay.com"))
        assertTrue(isEbayHost("www.ebay.co.uk"))
        assertTrue(isEbayHost("WWW.EBAY.DE."))
        assertFalse(isEbayHost("ebay.evil.com"))
        assertFalse(isEbayHost("www.ebay.it.evil.com"))
        assertFalse(isEbayHost("notebay.it"))
        assertFalse(isEbayHost(""))
        assertFalse(isEbayHost(null))
    }

    @Test
    fun ebayNavigationAndAuthPathsWorkCorrectly() {
        assertTrue(isAllowedEbayNavigationHost("www.ebay.it"))
        assertTrue(isAllowedEbayNavigationHost("signin.ebay.it"))
        assertTrue(isAllowedEbayNavigationHost("accounts.google.com"))
        assertTrue(isAllowedEbayNavigationHost("appleid.apple.com"))
        assertTrue(isAllowedEbayNavigationHost("challenges.cloudflare.com"))
        assertTrue(isAllowedEbayNavigationHost("bridge.example.org", oauthRedirectHost = "bridge.example.org"))
        assertFalse(isAllowedEbayNavigationHost("evil.example"))
        assertFalse(isAllowedEbayNavigationHost("evil.example", oauthRedirectHost = "bridge.example.org"))

        assertTrue(isEbayAuthOrErrorUrl("signin.ebay.it", "/ws/eBayISAPI.dll"))
        assertTrue(isEbayAuthOrErrorUrl("auth.ebay.com", "/oauth2/authorize"))
        assertTrue(isEbayAuthOrErrorUrl("www.ebay.com", "/n/error"))
        assertTrue(isEbayAuthOrErrorUrl("www.ebay.it", "/splashui/captcha"))
        assertFalse(isEbayAuthOrErrorUrl("www.ebay.it", "/cnt/ViewMessage"))

        assertTrue(isEbayInboxOrAccountPath("/cnt/ViewMessage"))
        assertTrue(isEbayInboxOrAccountPath("/mye/myebay/summary"))
        assertFalse(isEbayInboxOrAccountPath("/n/error"))
        assertFalse(isEbayInboxOrAccountPath("/"))
    }

    @Test
    fun subitoNavigationAllowsSubitoAndSsoProvidersOnly() {
        assertTrue(isSubitoHost("areariservata.subito.it"))
        assertFalse(isSubitoHost("subito.it.evil.com"))
        assertTrue(isAllowedSubitoNavigationHost("accounts.google.com"))
        assertTrue(isAllowedSubitoNavigationHost("appleid.apple.com"))
        assertFalse(isAllowedSubitoNavigationHost("evil.example"))
        assertFalse(isAllowedSubitoNavigationHost("google.com.evil.example"))
    }

    private fun parts(scheme: String, host: String, path: String, state: String? = null, port: Int = -1) =
        UrlParts(scheme = scheme, host = host, port = port, path = path, state = state)

    @Test
    fun oauthCodeOnlyFromConfiguredRedirectWithMatchingState() {
        val redirect = parts("https", "bridge.example.org", "/ebay/callback")
        assertTrue(isAcceptedOAuthCallback(parts("https", "bridge.example.org", "/ebay/callback/", "s1"), "s1", redirect))
        assertFalse(isAcceptedOAuthCallback(parts("https", "evil.example", "/ebay/callback", "s1"), "s1", redirect))
        assertFalse(isAcceptedOAuthCallback(parts("https", "bridge.example.org", "/other", "s1"), "s1", redirect))
        assertFalse(isAcceptedOAuthCallback(parts("https", "bridge.example.org", "/ebay/callback", "s2"), "s1", redirect))
        assertFalse(isAcceptedOAuthCallback(parts("http", "bridge.example.org", "/ebay/callback", "s1"), "s1", redirect))
    }

    @Test
    fun oauthWithRuNameRedirectRequiresHttps() {
        assertTrue(isAcceptedOAuthCallback(parts("https", "auth2.ebay.com", "/oauth2/ThirdPartyAuthSucessFailure.html"), null, null))
        assertFalse(isAcceptedOAuthCallback(parts("http", "auth2.ebay.com", "/x"), null, null))
    }

    @Test
    fun subitoAllowsDataDomeChallengePage() {
        assertTrue(isAllowedSubitoNavigationHost("geo.captcha-delivery.com"))
        assertFalse(isAllowedSubitoNavigationHost("captcha-delivery.com.evil.example"))
    }

    @Test
    fun vintedNavigationAllowsVintedAndSsoOrChallengeProvidersOnly() {
        assertTrue(isVintedHost("www.vinted.it"))
        assertTrue(isVintedHost("vinted.fr"))
        assertTrue(isVintedHost("www.vinted.co.uk"))
        assertFalse(isVintedHost("vinted.evil.com"))
        assertFalse(isVintedHost("www.vinted.it.evil.com"))
        assertTrue(isAllowedVintedNavigationHost("www.vinted.it"))
        assertTrue(isAllowedVintedNavigationHost("accounts.google.com"))
        assertTrue(isAllowedVintedNavigationHost("appleid.apple.com"))
        assertTrue(isAllowedVintedNavigationHost("geo.captcha-delivery.com"))
        assertTrue(isAllowedVintedNavigationHost("challenges.cloudflare.com"))
        assertFalse(isAllowedVintedNavigationHost("evil.example"))
    }

    private fun fakeJwt(payloadJson: String): String {
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"HS256\"}".toByteArray(StandardCharsets.UTF_8))
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadJson.toByteArray(StandardCharsets.UTF_8))
        return "$header.$payload.sig"
    }

    @Test
    fun extractVintedAccessTokenUserIdAcceptsAuthenticatedJwtOnly() {
        val userJwt = fakeJwt("""{"sub":"123456","scope":"user"}""")
        assertEquals("123456", extractVintedAccessTokenUserId("_vinted_fr_session=abc; access_token_web=$userJwt"))

        val anonJwt = fakeJwt("""{"sub":"123456","scope":"anonymous"}""")
        assertNull(extractVintedAccessTokenUserId("access_token_web=$anonJwt"))

        val noSubJwt = fakeJwt("""{"scope":"user"}""")
        assertNull(extractVintedAccessTokenUserId("access_token_web=$noSubJwt"))

        assertNull(extractVintedAccessTokenUserId("_vinted_fr_session=abc"))
    }

    @Test
    fun airbnbNavigationAndPathsWorkCorrectly() {
        assertTrue(isAirbnbHost("www.airbnb.it"))
        assertTrue(isAirbnbHost("airbnb.com"))
        assertTrue(isAirbnbHost("www.airbnb.co.uk"))
        assertTrue(isAirbnbHost("m.airbnb.fr"))
        assertFalse(isAirbnbHost("airbnb.evil.com"))
        assertFalse(isAirbnbHost("www.airbnb.it.evil.com"))
        assertFalse(isAirbnbHost("notairbnb.it"))
        assertFalse(isAirbnbHost(null))

        assertTrue(isAllowedAirbnbNavigationHost("www.airbnb.it"))
        assertTrue(isAllowedAirbnbNavigationHost("accounts.google.com"))
        assertTrue(isAllowedAirbnbNavigationHost("appleid.apple.com"))
        assertTrue(isAllowedAirbnbNavigationHost("client-api.arkoselabs.com"))
        assertTrue(isAllowedAirbnbNavigationHost("challenges.cloudflare.com"))
        assertFalse(isAllowedAirbnbNavigationHost("evil.example"))
        assertFalse(isAllowedAirbnbNavigationHost("arkoselabs.com.evil.example"))

        assertTrue(isAirbnbAuthOrErrorUrl("www.airbnb.it", "/login"))
        assertTrue(isAirbnbAuthOrErrorUrl("www.airbnb.it", "/signup_login"))
        assertTrue(isAirbnbAuthOrErrorUrl("www.airbnb.it", "/challenge"))
        assertFalse(isAirbnbAuthOrErrorUrl("www.airbnb.it", "/guest/messages"))

        assertTrue(isAirbnbInboxOrAccountPath("/guest/messages"))
        assertTrue(isAirbnbInboxOrAccountPath("/hosting/inbox/folder/all"))
        assertFalse(isAirbnbInboxOrAccountPath("/login"))
        assertFalse(isAirbnbInboxOrAccountPath("/"))
    }

    @Test
    fun extractAirbnbAuthUserIdAndSessionCookieDetection() {
        val userJwt = fakeJwt("""{"sub":"777"}""")
        assertEquals("777", extractAirbnbAuthUserId("_airbed_session_id=s1; _aat=$userJwt"))
        assertNull(extractAirbnbAuthUserId("_airbed_session_id=s1"))
        assertTrue(hasAirbnbSessionCookie("_airbed_session_id=s1"))
        assertTrue(hasAirbnbSessionCookie("_aat=$userJwt"))
        assertFalse(hasAirbnbSessionCookie("bev=abc; everest_cookie=xyz"))
    }

    @Test
    fun wallapopNavigationAndPathsWorkCorrectly() {
        assertTrue(isWallapopHost("it.wallapop.com"))
        assertTrue(isWallapopHost("es.wallapop.com"))
        assertTrue(isWallapopHost("iam.wallapop.com"))
        assertTrue(isWallapopHost("wallapop.com"))
        assertFalse(isWallapopHost("wallapop.evil.com"))
        assertFalse(isWallapopHost("it.wallapop.com.evil.com"))
        assertFalse(isWallapopHost("notwallapop.com"))
        assertFalse(isWallapopHost(null))

        assertTrue(isWallapopWebHost("it.wallapop.com"))
        assertTrue(isWallapopWebHost("es.wallapop.com"))
        assertTrue(isWallapopWebHost("www.wallapop.com"))
        assertFalse(isWallapopWebHost("iam.wallapop.com"))
        assertFalse(isWallapopWebHost("auth.wallapop.com"))

        assertTrue(isAllowedWallapopNavigationHost("it.wallapop.com"))
        assertTrue(isAllowedWallapopNavigationHost("iam.wallapop.com"))
        assertTrue(isAllowedWallapopNavigationHost("accounts.google.com"))
        assertTrue(isAllowedWallapopNavigationHost("appleid.apple.com"))
        assertTrue(isAllowedWallapopNavigationHost("challenges.cloudflare.com"))
        assertFalse(isAllowedWallapopNavigationHost("evil.example"))

        assertTrue(isWallapopAuthPath("/login"))
        assertTrue(isWallapopAuthPath("/auth/callback"))
        assertTrue(isWallapopAuthPath("/welcome"))
        assertFalse(isWallapopAuthPath("/app/chat"))
        assertFalse(isWallapopAuthPath("/app/catalog/published"))
    }

    @Test
    fun extractWallapopAccessTokenUserIdAndSessionCookieDetection() {
        val userJwt = fakeJwt("""{"hashed_sub":"me_hash_999","scope":"user"}""")
        assertEquals(
            "me_hash_999",
            extractWallapopAccessTokenUserId("device_id=d1; accessToken=$userJwt"),
        )

        val anonJwt = fakeJwt("""{"hashed_sub":"me_hash_999","scope":"anonymous"}""")
        assertNull(extractWallapopAccessTokenUserId("accessToken=$anonJwt"))
        assertNull(extractWallapopAccessTokenUserId("device_id=d1"))

        assertTrue(hasWallapopSessionCookie("__Secure-next-auth.session-token=sess123; device_id=d1"))
        assertFalse(hasWallapopSessionCookie("device_id=d1"))
    }
}

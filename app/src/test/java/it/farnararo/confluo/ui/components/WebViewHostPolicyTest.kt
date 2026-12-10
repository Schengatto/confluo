package it.farnararo.confluo.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}

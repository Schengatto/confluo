package it.farnararo.confluo.ui.components

/**
 * Pure host/URL checks used by the login WebViews (no android.net dependency, so they are unit
 * testable). Hosts are compared on label boundaries: "ebay.it" and "www.ebay.it" match,
 * "ebay.evil.com" or "notebay.it" do not.
 */

/** eBay marketplaces' registrable domains (ebay.<tld>). */
private val EBAY_DOMAINS = listOf(
    "ebay.com", "ebay.it", "ebay.de", "ebay.fr", "ebay.es", "ebay.co.uk", "ebay.ie", "ebay.at",
    "ebay.ch", "ebay.be", "ebay.nl", "ebay.pl", "ebay.ca", "ebay.com.au", "ebay.com.hk",
    "ebay.com.sg", "ebay.com.my", "ebay.ph", "ebay.in", "ebay.co.jp", "ebay.cn",
)

/** Subito.it own domains. */
private val SUBITO_DOMAINS = listOf("subito.it")

/** Wallapop own domains (country subdomains live under wallapop.com, plus iam/auth). */
private val WALLAPOP_DOMAINS = listOf("wallapop.com")

/** Wallapop web hosts eligible for session capture (excludes iam./auth. subdomains). */
private val WALLAPOP_WEB_HOSTS = setOf(
    "wallapop.com",
    "www.wallapop.com",
    "it.wallapop.com",
    "es.wallapop.com",
    "fr.wallapop.com",
    "pt.wallapop.com",
    "uk.wallapop.com",
)

/** Vinted marketplaces' registrable domains (vinted.<tld>). */
private val VINTED_DOMAINS = listOf(
    "vinted.it", "vinted.fr", "vinted.de", "vinted.es", "vinted.co.uk", "vinted.com",
    "vinted.nl", "vinted.be", "vinted.pt", "vinted.pl", "vinted.at", "vinted.cz",
    "vinted.sk", "vinted.hu", "vinted.ro", "vinted.se", "vinted.dk", "vinted.fi",
    "vinted.lt", "vinted.lu", "vinted.gr", "vinted.hr", "vinted.ie",
)

/** Airbnb regional registrable domains (airbnb.<tld>). */
private val AIRBNB_DOMAINS = listOf(
    "airbnb.com", "airbnb.it", "airbnb.co.uk", "airbnb.fr", "airbnb.de", "airbnb.es",
    "airbnb.pt", "airbnb.nl", "airbnb.be", "airbnb.ch", "airbnb.at", "airbnb.ie",
    "airbnb.pl", "airbnb.se", "airbnb.dk", "airbnb.no", "airbnb.fi", "airbnb.gr",
    "airbnb.cz", "airbnb.hu", "airbnb.ro", "airbnb.hr", "airbnb.ca", "airbnb.com.au",
    "airbnb.co.jp", "airbnb.com.br", "airbnb.mx", "airbnb.co.in", "airbnb.co.nz",
    "airbnb.com.sg", "airbnb.com.hk", "airbnb.com.tw", "airbnb.co.kr", "airbnb.ae",
    "airbnb.co.za",
)

/** Identity providers and anti-bot challenge hosts allowed during marketplace login. */
private val MARKETPLACE_SSO_DOMAINS = listOf(
    "google.com", "google.it", "gstatic.com", "googleusercontent.com",
    "apple.com",
    "facebook.com", "facebook.net",
    "captcha-delivery.com",
    "challenges.cloudflare.com",
    "hcaptcha.com",
    "recaptcha.net",
)

/** Identity providers Subito's login may send the user to. */
private val SUBITO_SSO_DOMAINS = MARKETPLACE_SSO_DOMAINS + listOf(
    "adevinta.com", "adevinta.it",
)

/** Identity providers and anti-bot challenge hosts Airbnb's login may use. */
private val AIRBNB_SSO_DOMAINS = MARKETPLACE_SSO_DOMAINS + listOf(
    "arkoselabs.com", "funcaptcha.com",
)

internal fun hostMatchesDomain(host: String?, domain: String): Boolean {
    val h = host?.lowercase()?.trimEnd('.') ?: return false
    if (h.isEmpty()) return false
    return h == domain || h.endsWith(".$domain")
}

internal fun isEbayHost(host: String?): Boolean = EBAY_DOMAINS.any { hostMatchesDomain(host, it) }

internal fun isSubitoHost(host: String?): Boolean = SUBITO_DOMAINS.any { hostMatchesDomain(host, it) }

internal fun isVintedHost(host: String?): Boolean = VINTED_DOMAINS.any { hostMatchesDomain(host, it) }

internal fun isAirbnbHost(host: String?): Boolean = AIRBNB_DOMAINS.any { hostMatchesDomain(host, it) }

internal fun isWallapopHost(host: String?): Boolean = WALLAPOP_DOMAINS.any { hostMatchesDomain(host, it) }

internal fun isWallapopWebHost(host: String?): Boolean {
    val h = host?.lowercase()?.trimEnd('.') ?: return false
    return h in WALLAPOP_WEB_HOSTS
}

/** Main-frame navigations allowed inside the Wallapop login WebView. */
internal fun isAllowedWallapopNavigationHost(host: String?): Boolean =
    isWallapopHost(host) || MARKETPLACE_SSO_DOMAINS.any { hostMatchesDomain(host, it) }

/** True for Wallapop sign-in, OAuth, or onboarding paths where cookies must not be captured. */
internal fun isWallapopAuthPath(path: String?): Boolean {
    val lower = path?.lowercase().orEmpty()
    return lower.contains("/login") ||
        lower.contains("/signup") ||
        lower.contains("/register") ||
        lower.contains("/auth") ||
        lower.contains("/signin") ||
        lower.contains("/oauth") ||
        lower.contains("/welcome")
}

/** Main-frame navigations allowed inside the Subito login WebView. */
internal fun isAllowedSubitoNavigationHost(host: String?): Boolean =
    isSubitoHost(host) || SUBITO_SSO_DOMAINS.any { hostMatchesDomain(host, it) }

/** Main-frame navigations allowed inside the Vinted login WebView. */
internal fun isAllowedVintedNavigationHost(host: String?): Boolean =
    isVintedHost(host) || MARKETPLACE_SSO_DOMAINS.any { hostMatchesDomain(host, it) }

/** Main-frame navigations allowed inside the Airbnb login WebView. */
internal fun isAllowedAirbnbNavigationHost(host: String?): Boolean =
    isAirbnbHost(host) || AIRBNB_SSO_DOMAINS.any { hostMatchesDomain(host, it) }

/** Main-frame navigations allowed inside the eBay login WebView. */
internal fun isAllowedEbayNavigationHost(host: String?, oauthRedirectHost: String? = null): Boolean {
    if (isEbayHost(host) || MARKETPLACE_SSO_DOMAINS.any { hostMatchesDomain(host, it) }) return true
    if (!oauthRedirectHost.isNullOrBlank() && host.equals(oauthRedirectHost, ignoreCase = true)) return true
    return false
}

/** True for eBay sign-in, OAuth, challenge, or error URLs where cookies must not be captured. */
internal fun isEbayAuthOrErrorUrl(host: String?, path: String?): Boolean {
    val h = host?.lowercase()?.trimEnd('.').orEmpty()
    val p = path?.lowercase().orEmpty()
    if (h.startsWith("signin.") || h.startsWith("auth.") || h.startsWith("auth2.") || h.startsWith("accounts.")) {
        return true
    }
    return p.contains("/signin") ||
        p.contains("/splashui") ||
        p.contains("/n/error") ||
        p.contains("/challenge") ||
        p.contains("/captcha") ||
        p.contains("/ws/ebayisapi.dll")
}

/** True for eBay web paths that host authenticated messaging or account views. */
internal fun isEbayInboxOrAccountPath(path: String?): Boolean {
    val p = path?.lowercase().orEmpty()
    return p.startsWith("/cnt/viewmessage") ||
        p.startsWith("/cnt/") ||
        p.startsWith("/mye/") ||
        p.startsWith("/mesg")
}

/** True for Airbnb login, signup, challenge, or error URLs where cookies must not be captured. */
internal fun isAirbnbAuthOrErrorUrl(host: String?, path: String?): Boolean {
    val h = host?.lowercase()?.trimEnd('.').orEmpty()
    val p = path?.lowercase().orEmpty()
    if (h.startsWith("auth.") || h.startsWith("accounts.")) return true
    return p.contains("/login") ||
        p.contains("/signup") ||
        p.contains("/authenticate") ||
        p.contains("/oauth") ||
        p.contains("/challenge") ||
        p.contains("/captcha") ||
        p.contains("/error")
}

/** True for Airbnb web paths that host authenticated messaging or account views. */
internal fun isAirbnbInboxOrAccountPath(path: String?): Boolean {
    val p = path?.lowercase().orEmpty()
    return p.startsWith("/guest/messages") ||
        p.startsWith("/guest/inbox") ||
        p.startsWith("/hosting/inbox") ||
        p.startsWith("/hosting/messages") ||
        p.startsWith("/messages") ||
        p.startsWith("/inbox") ||
        p.startsWith("/account-settings")
}

/** The parts of a URL the OAuth callback check needs (parsed by the caller, e.g. with android.net.Uri). */
internal data class UrlParts(
    val scheme: String?,
    val host: String?,
    val port: Int,
    val path: String?,
    val state: String?,
)

/**
 * Whether [callback] may carry the OAuth authorization code:
 * - when the authorize URL had a `state` ([expectedState]), the callback must echo it
 *   (anti login-CSRF);
 * - when `redirect_uri` is a URL ([redirect]), the callback must be that URL (scheme, host, port
 *   and path); otherwise (e.g. an eBay RuName) only https callbacks are accepted.
 */
internal fun isAcceptedOAuthCallback(callback: UrlParts, expectedState: String?, redirect: UrlParts?): Boolean {
    if (!expectedState.isNullOrEmpty() && callback.state != expectedState) return false
    if (redirect == null) return callback.scheme.equals("https", ignoreCase = true)
    return callback.scheme.equals(redirect.scheme, ignoreCase = true) &&
        callback.host.equals(redirect.host, ignoreCase = true) &&
        callback.port == redirect.port &&
        normalizePath(callback.path) == normalizePath(redirect.path)
}

private fun normalizePath(path: String?): String = path.orEmpty().trimEnd('/')

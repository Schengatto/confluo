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

/** Identity providers Subito's login may send the user to. */
private val SUBITO_SSO_DOMAINS = listOf(
    "google.com", "google.it", "gstatic.com",
    "apple.com",
    "facebook.com", "facebook.net",
    "adevinta.com", "adevinta.it",
    // DataDome, l'anti-bot di Subito: la pagina di verifica può aprirsi nel frame principale.
    "captcha-delivery.com",
)

internal fun hostMatchesDomain(host: String?, domain: String): Boolean {
    val h = host?.lowercase()?.trimEnd('.') ?: return false
    if (h.isEmpty()) return false
    return h == domain || h.endsWith(".$domain")
}

internal fun isEbayHost(host: String?): Boolean = EBAY_DOMAINS.any { hostMatchesDomain(host, it) }

internal fun isSubitoHost(host: String?): Boolean = SUBITO_DOMAINS.any { hostMatchesDomain(host, it) }

/** Main-frame navigations allowed inside the Subito login WebView. */
internal fun isAllowedSubitoNavigationHost(host: String?): Boolean =
    isSubitoHost(host) || SUBITO_SSO_DOMAINS.any { hostMatchesDomain(host, it) }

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

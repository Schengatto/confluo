package it.farnararo.confluo.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import it.farnararo.confluo.BuildConfig
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

private const val EBAY_WEB_INBOX_URL = "https://www.ebay.it/cnt/ViewMessage"

private const val EBAY_SESSION_PROBE_JS = """
(function() {
  try {
    var hasLoginForm = !!document.querySelector(
      '#signin-form, form[action*="signin"], input[name="userid"], input[name="pass"], #userid'
    );
    var lowerTitle = (document.title || '').toLowerCase();
    var isErrorOrChallenge =
      lowerTitle.indexOf('error') !== -1 ||
      lowerTitle.indexOf('errore') !== -1 ||
      lowerTitle.indexOf('security measure') !== -1 ||
      lowerTitle.indexOf('misura di sicurezza') !== -1 ||
      !!document.querySelector('#captcha_form, iframe[src*="captcha"], iframe[src*="hcaptcha"]');
    var username = '';
    if (window.GH && window.GH.user) {
      username = String(window.GH.user).trim();
    }
    if (!username) {
      var ug = document.querySelector('#gh-ug, [data-testid="gh-ug"]');
      if (ug) {
        var text = (ug.textContent || '').trim();
        var lower = text.toLowerCase();
        if (text && lower.indexOf('accedi') === -1 && lower.indexOf('sign in') === -1 && lower.indexOf('registrati') === -1) {
          var b = ug.querySelector('b, strong, span');
          username = ((b && b.textContent) || text).replace(/^(ciao|hi|hello)\s+/i, '').replace(/[!,\s]+$/g, '').trim();
        }
      }
    }
    var srt = '';
    var metaSrt = document.querySelector('meta[name="srt"], input[name="srt"]');
    if (metaSrt) {
      srt = (metaSrt.getAttribute('content') || metaSrt.getAttribute('value') || metaSrt.value || '').trim();
    }
    return JSON.stringify({
      hasLoginForm: hasLoginForm,
      isErrorOrChallenge: isErrorOrChallenge,
      username: username,
      srt: srt
    });
  } catch (e) {
    return JSON.stringify({ hasLoginForm: false, isErrorOrChallenge: false, username: '', srt: '' });
  }
})();
"""

private fun cleanEbayChromeUserAgent(rawUa: String?): String =
    rawUa.orEmpty()
        .replace("; wv)", ")")
        .replace("; wv;", ";")
        .trim()

private fun decodeJsJsonResult(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val unwrapped = runCatching {
        if (raw.startsWith("\"") && raw.endsWith("\"")) {
            JSONObject("{\"v\":$raw}").getString("v")
        } else {
            raw
        }
    }.getOrDefault(raw)
    return runCatching { JSONObject(unwrapped) }.getOrNull()
}

/**
 * Full-screen in-app WebView dialog for eBay login.
 *
 * When [authorizeUrl] is provided, runs the OAuth 2.0 flow and intercepts `?code=...`.
 * Otherwise loads eBay Messages (`/cnt/ViewMessage`), lets the user sign in (including
 * SSO / anti-bot challenges), verifies the authenticated session, and captures cookies,
 * User-Agent, and any detected username / CSRF token to forward to `@ebaybot`.
 */
private fun Uri.toUrlParts() = UrlParts(
    scheme = scheme,
    host = host,
    port = port,
    path = path,
    state = getQueryParameter("state"),
)

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EbayWebViewDialog(
    authorizeUrl: String? = null,
    title: String = "Accedi a eBay",
    onCapturedJson: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var isLoading by remember { mutableStateOf(true) }
    var statusHint by remember { mutableStateOf("Accedi con il tuo account eBay...") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val isOAuthMode = !authorizeUrl.isNullOrBlank()
    val startUrl = authorizeUrl?.takeIf { it.isNotBlank() } ?: EBAY_WEB_INBOX_URL
    val redirectUri = remember(authorizeUrl) {
        if (authorizeUrl.isNullOrBlank()) ""
        else runCatching { Uri.parse(authorizeUrl).getQueryParameter("redirect_uri").orEmpty() }.getOrDefault("")
    }
    val expectedState = remember(authorizeUrl) {
        if (authorizeUrl.isNullOrBlank()) null
        else runCatching { Uri.parse(authorizeUrl).getQueryParameter("state") }.getOrNull()
    }
    val redirectParts = remember(redirectUri) {
        redirectUri.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?.let { runCatching { Uri.parse(it).toUrlParts() }.getOrNull() }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            containerColor = ConfluoBackground,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = ConfluoSurface),
                    title = {
                        Column {
                            Text(
                                text = title,
                                color = ConfluoTextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                            )
                            Text(
                                text = statusHint,
                                color = ConfluoTextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Chiudi",
                                tint = ConfluoTextPrimary,
                            )
                        }
                    },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                if (isLoading) {
                    LinearProgressIndicator(
                        color = ConfluoPrimary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val submitted = AtomicBoolean(false)
                            var sawSignInPage = false
                            var redirectedToInboxAfterLogin = false
                            var effectiveUserAgent = ""
                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.removeAllCookies(null)
                            cookieManager.flush()

                            lateinit var wv: WebView

                            // Hands the result over once, then wipes the eBay session from the shared WebView cookie jar.
                            fun finishWith(json: String) {
                                wv.post {
                                    wv.stopLoading()
                                    wv.loadUrl("about:blank")
                                    cookieManager.removeAllCookies(null)
                                    cookieManager.flush()
                                    onCapturedJson(json)
                                }
                            }

                            fun collectEbayCookies(baseUrl: String, rawUrl: String): String {
                                cookieManager.flush()
                                val host = runCatching { Uri.parse(baseUrl).host.orEmpty() }.getOrDefault("www.ebay.it")
                                val rootDomain = host.removePrefix("www.").removePrefix("m.")
                                return listOf(
                                    cookieManager.getCookie(baseUrl),
                                    cookieManager.getCookie("https://www.$rootDomain"),
                                    cookieManager.getCookie("https://$rootDomain"),
                                    cookieManager.getCookie(rawUrl),
                                ).filterNotNull()
                                    .flatMap { it.split(";") }
                                    .map { it.trim() }
                                    .filter { it.contains("=") }
                                    .distinctBy { it.substringBefore("=").trim() }
                                    .joinToString("; ")
                            }

                            fun trackNavigationHints(rawUrl: String?) {
                                if (rawUrl.isNullOrBlank()) return
                                val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return
                                val host = (uri.host ?: "").lowercase()
                                val path = (uri.path ?: "").lowercase()
                                when {
                                    path.contains("/splashui") || path.contains("captcha") || host.contains("captcha") -> {
                                        statusHint = "Completa la verifica di sicurezza eBay..."
                                    }
                                    host.startsWith("signin.") || host.startsWith("auth.") || host.startsWith("accounts.") ||
                                        path.contains("/signin") || hostMatchesDomain(host, "google.com") ||
                                        hostMatchesDomain(host, "apple.com") || hostMatchesDomain(host, "facebook.com") -> {
                                        sawSignInPage = true
                                        statusHint = "Accedi con il tuo account eBay..."
                                    }
                                }
                            }

                            fun maybeCaptureWebCookies(rawUrl: String?) {
                                if (isOAuthMode || submitted.get() || rawUrl.isNullOrBlank()) return
                                val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return
                                val host = (uri.host ?: "").lowercase()
                                val path = uri.path.orEmpty()
                                if (!uri.scheme.equals("https", ignoreCase = true) || !isEbayHost(host)) return
                                if (isEbayAuthOrErrorUrl(host, path)) {
                                    trackNavigationHints(rawUrl)
                                    return
                                }

                                // If the user finished signing in and landed on eBay's homepage,
                                // gently move to Messages so we capture cookies + page metadata there.
                                val onInboxOrAccount = isEbayInboxOrAccountPath(path)
                                if (!onInboxOrAccount) {
                                    if (sawSignInPage && !redirectedToInboxAfterLogin) {
                                        redirectedToInboxAfterLogin = true
                                        statusHint = "Apertura messaggi eBay..."
                                        val targetHost = if (host.startsWith("m.")) "www.${host.removePrefix("m.")}" else host
                                        wv.postDelayed({
                                            if (!submitted.get()) {
                                                wv.loadUrl("https://$targetHost/cnt/ViewMessage")
                                            }
                                        }, 1_000L)
                                    }
                                    return
                                }

                                val normalizedHost = if (host.startsWith("m.")) "www.${host.removePrefix("m.")}" else host
                                val baseUrl = "https://$normalizedHost"
                                val cookies = collectEbayCookies(baseUrl, rawUrl)
                                val hasSessionCookies = cookies.contains("s=") ||
                                    cookies.contains("nonsession=") ||
                                    cookies.contains("dp1=")
                                if (!hasSessionCookies || cookies.length < 20) return

                                // Probe the loaded DOM before accepting: eBay sets guest cookies
                                // (s, nonsession, ebay) even before sign-in, so we must confirm
                                // we are actually authenticated and not on a login/error/captcha page.
                                wv.evaluateJavascript(EBAY_SESSION_PROBE_JS) { rawProbe ->
                                    if (submitted.get()) return@evaluateJavascript
                                    val probe = decodeJsJsonResult(rawProbe) ?: return@evaluateJavascript
                                    val hasLoginForm = probe.optBoolean("hasLoginForm", false)
                                    val isErrorOrChallenge = probe.optBoolean("isErrorOrChallenge", false)
                                    if (hasLoginForm || isErrorOrChallenge) {
                                        if (hasLoginForm) {
                                            sawSignInPage = true
                                            statusHint = "Accedi con il tuo account eBay..."
                                        } else {
                                            statusHint = "Completa la verifica di sicurezza eBay..."
                                        }
                                        return@evaluateJavascript
                                    }

                                    val username = probe.optString("username", "").trim()
                                    val srt = probe.optString("srt", "").trim()
                                    val confirmedAuth = sawSignInPage || username.isNotBlank() || srt.isNotBlank()
                                    if (!confirmedAuth) return@evaluateJavascript

                                    if (!submitted.compareAndSet(false, true)) return@evaluateJavascript
                                    statusHint = "Sessione eBay acquisita..."
                                    if (BuildConfig.DEBUG) {
                                        Log.d("ConfluoWizard", "eBay web session captured (user=${username.ifBlank { "unknown" }})")
                                    }
                                    val json = JSONObject().apply {
                                        put("cookies", cookies)
                                        put("base_url", baseUrl)
                                        if (username.isNotBlank()) {
                                            put("username", username)
                                        }
                                        if (srt.isNotBlank()) {
                                            put("csrf_token", srt)
                                        }
                                        if (effectiveUserAgent.isNotBlank()) {
                                            put("user_agent", effectiveUserAgent)
                                        }
                                    }.toString()
                                    finishWith(json)
                                }
                            }

                            fun handleOAuthCallbackUrl(rawUrl: String?): Boolean {
                                if (!isOAuthMode || rawUrl.isNullOrBlank()) return false
                                val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return false
                                // e.g. about:blank: opaque URIs have no query parameters (and would throw).
                                if (!uri.isHierarchical) return false
                                val code = uri.getQueryParameter("code")
                                // Only the configured redirect (with the matching state) may deliver the code.
                                if (!code.isNullOrBlank() && isAcceptedOAuthCallback(uri.toUrlParts(), expectedState, redirectParts)) {
                                    if (!submitted.compareAndSet(false, true)) return true
                                    statusHint = "Autorizzazione eBay acquisita..."
                                    val json = JSONObject().apply {
                                        put("code", code)
                                        if (redirectUri.isNotBlank()) {
                                            put("redirect_uri", redirectUri)
                                        }
                                    }.toString()
                                    finishWith(json)
                                    return true
                                }
                                val error = uri.getQueryParameter("error")
                                if (!error.isNullOrBlank()) {
                                    val desc = uri.getQueryParameter("error_description")
                                    statusHint = desc?.takeIf { it.isNotBlank() } ?: "Errore eBay: $error"
                                }
                                return false
                            }

                            wv = WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.setSupportMultipleWindows(false)
                                effectiveUserAgent = cleanEbayChromeUserAgent(settings.userAgentString)
                                if (effectiveUserAgent.isNotBlank()) {
                                    settings.userAgentString = effectiveUserAgent
                                }
                                cookieManager.setAcceptThirdPartyCookies(this, true)

                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        isLoading = newProgress < 100
                                    }
                                }

                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView,
                                        request: WebResourceRequest,
                                    ): Boolean {
                                        val url = request.url.toString()
                                        if (isOAuthMode && handleOAuthCallbackUrl(url)) return true
                                        if (!url.startsWith("http://") && !url.startsWith("https://")) {
                                            return true
                                        }
                                        if (request.isForMainFrame) {
                                            val host = request.url.host
                                            if (!isAllowedEbayNavigationHost(host, redirectParts?.host)) {
                                                if (BuildConfig.DEBUG) {
                                                    Log.d("ConfluoWizard", "eBay WebView blocked navigation to $host")
                                                }
                                                return true
                                            }
                                            trackNavigationHints(url)
                                        }
                                        return false
                                    }

                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        isLoading = true
                                        trackNavigationHints(url)
                                        if (isOAuthMode) {
                                            handleOAuthCallbackUrl(url)
                                        }
                                    }

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        isLoading = false
                                        if (isOAuthMode) {
                                            handleOAuthCallbackUrl(url)
                                        } else {
                                            maybeCaptureWebCookies(url)
                                        }
                                    }

                                    override fun doUpdateVisitedHistory(
                                        view: WebView?,
                                        url: String?,
                                        isReload: Boolean,
                                    ) {
                                        super.doUpdateVisitedHistory(view, url, isReload)
                                        trackNavigationHints(url)
                                        if (!isOAuthMode) {
                                            maybeCaptureWebCookies(url)
                                        }
                                    }
                                }

                                loadUrl(startUrl)
                            }
                            webViewRef = wv
                            wv
                        },
                    )
                }
            }
        }
    }
}

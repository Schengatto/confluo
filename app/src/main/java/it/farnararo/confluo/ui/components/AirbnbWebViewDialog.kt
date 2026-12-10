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
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

private const val AIRBNB_START_URL = "https://www.airbnb.it/guest/messages"

private const val AIRBNB_SESSION_PROBE_JS = """
(function() {
  try {
    var hasLoginForm = !!document.querySelector(
      'form[action*="login"], form[action*="authenticate"], input[name="user[email]"], input[data-testid="email-login-email"], button[data-testid="social-auth-button-google"]'
    );
    var lowerTitle = (document.title || '').toLowerCase();
    var isChallenge =
      lowerTitle.indexOf('captcha') !== -1 ||
      lowerTitle.indexOf('security') !== -1 ||
      !!document.querySelector('iframe[src*="arkoselabs"], iframe[src*="funcaptcha"], iframe[src*="captcha"], iframe[src*="hcaptcha"]');
    var csrf = '';
    var metaCsrf = document.querySelector('meta[name="csrf-token"]');
    if (metaCsrf) {
      csrf = (metaCsrf.getAttribute('content') || '').trim();
    }
    var apiKey = '';
    var metaKey = document.querySelector('meta[name="airbnb-api-key"]');
    if (metaKey) {
      apiKey = (metaKey.getAttribute('content') || '').trim();
    }
    if (!apiKey) {
      var html = document.documentElement ? document.documentElement.innerHTML : '';
      var m = html.match(/"api_config"\s*:\s*\{[^{}]*?"key"\s*:\s*"([A-Za-z0-9_-]{12,})"/i);
      if (m && m[1]) apiKey = m[1];
    }
    var inboxHash = '';
    try {
      var entries = performance.getEntriesByType('resource') || [];
      for (var i = 0; i < entries.length; i++) {
        var mHash = String(entries[i].name || '').match(/\/api\/v3\/ViaductInboxData\/([a-f0-9]{64})/i);
        if (mHash && mHash[1]) { inboxHash = mHash[1]; break; }
      }
    } catch (e2) {}
    return JSON.stringify({
      hasLoginForm: hasLoginForm,
      isChallenge: isChallenge,
      csrf: csrf,
      apiKey: apiKey,
      inboxHash: inboxHash
    });
  } catch (e) {
    return JSON.stringify({ hasLoginForm: false, isChallenge: false, csrf: '', apiKey: '', inboxHash: '' });
  }
})();
"""

private val AIRBNB_JWT_SUB_RE = Regex(""""(?:sub|user_id)"\s*:\s*(?:"([^"]*)"|(\d+))""")

internal fun extractAirbnbAuthUserId(cookieHeader: String): String? {
    val token = cookieHeader.split(";")
        .map { it.trim() }
        .firstOrNull { it.startsWith("_aat=") }
        ?.substringAfter("=")
        ?.trim()
        ?: return null
    val parts = token.split(".")
    if (parts.size < 2) return null
    return runCatching {
        val decoded = Base64.getUrlDecoder().decode(parts[1])
        val payload = String(decoded, StandardCharsets.UTF_8)
        val match = AIRBNB_JWT_SUB_RE.find(payload) ?: return null
        val sub = (match.groupValues[1].ifBlank { match.groupValues[2] }).trim()
        sub.takeIf { it.isNotBlank() && it != "null" && it != "0" }
    }.getOrNull()
}

internal fun hasAirbnbSessionCookie(cookieHeader: String): Boolean {
    val cookies = cookieHeader.split(";")
        .map { it.trim() }
        .filter { it.contains("=") }
        .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
    val hasSession = !cookies["_airbed_session_id"].isNullOrBlank()
    val hasAat = !cookies["_aat"].isNullOrBlank()
    return hasAat || hasSession
}

private fun cleanAirbnbChromeUserAgent(rawUa: String?): String =
    rawUa.orEmpty()
        .replace("; wv)", ")")
        .replace("; wv;", ";")
        .trim()

private fun decodeAirbnbJsJson(raw: String?): JSONObject? {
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
 * Full-screen in-app WebView dialog for Airbnb login.
 *
 * Loads Airbnb Messages (`/guest/messages`), lets the user sign in (including SSO or
 * anti-bot challenges), verifies the authenticated session, and captures session cookies,
 * API key, CSRF token, and User-Agent to forward as JSON to `@airbnbbot`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AirbnbWebViewDialog(
    title: String = "Accedi ad Airbnb",
    onCapturedJson: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var isLoading by remember { mutableStateOf(true) }
    var statusHint by remember { mutableStateOf("Accedi con il tuo account Airbnb...") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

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

                            fun finishWith(json: String) {
                                wv.post {
                                    wv.stopLoading()
                                    wv.loadUrl("about:blank")
                                    cookieManager.removeAllCookies(null)
                                    cookieManager.flush()
                                    onCapturedJson(json)
                                }
                            }

                            fun collectAirbnbCookies(baseUrl: String, currentUrl: String): String {
                                cookieManager.flush()
                                val host = runCatching { Uri.parse(baseUrl).host.orEmpty() }
                                    .getOrDefault("www.airbnb.it")
                                val rootDomain = host.removePrefix("www.").removePrefix("m.")
                                return listOf(
                                    cookieManager.getCookie(baseUrl),
                                    cookieManager.getCookie("https://www.$rootDomain"),
                                    cookieManager.getCookie("https://$rootDomain"),
                                    cookieManager.getCookie(currentUrl),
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
                                    path.contains("/challenge") || path.contains("captcha") ||
                                        host.contains("arkoselabs") || host.contains("captcha") -> {
                                        statusHint = "Completa la verifica di sicurezza Airbnb..."
                                    }
                                    path.contains("/login") || path.contains("/signup") ||
                                        path.contains("/authenticate") ||
                                        hostMatchesDomain(host, "google.com") ||
                                        hostMatchesDomain(host, "apple.com") ||
                                        hostMatchesDomain(host, "facebook.com") -> {
                                        sawSignInPage = true
                                        statusHint = "Accedi con il tuo account Airbnb..."
                                    }
                                }
                            }

                            fun maybeCaptureSession(rawUrl: String?) {
                                if (submitted.get() || rawUrl.isNullOrBlank()) return
                                val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return
                                val host = (uri.host ?: "").lowercase()
                                val path = uri.path.orEmpty()
                                if (!uri.scheme.equals("https", ignoreCase = true) || !isAirbnbHost(host)) {
                                    trackNavigationHints(rawUrl)
                                    return
                                }
                                if (isAirbnbAuthOrErrorUrl(host, path)) {
                                    trackNavigationHints(rawUrl)
                                    return
                                }

                                val normalizedHost = if (host.startsWith("m.")) {
                                    "www.${host.removePrefix("m.")}"
                                } else {
                                    host
                                }
                                val onInboxOrAccount = isAirbnbInboxOrAccountPath(path)
                                if (!onInboxOrAccount) {
                                    if (sawSignInPage && !redirectedToInboxAfterLogin) {
                                        redirectedToInboxAfterLogin = true
                                        statusHint = "Apertura messaggi Airbnb..."
                                        wv.postDelayed({
                                            if (!submitted.get()) {
                                                wv.loadUrl("https://$normalizedHost/guest/messages")
                                            }
                                        }, 1_000L)
                                    }
                                    return
                                }

                                val baseUrl = "https://$normalizedHost"
                                val cookies = collectAirbnbCookies(baseUrl, rawUrl)
                                if (!hasAirbnbSessionCookie(cookies) || cookies.length < 20) return
                                val jwtUserId = extractAirbnbAuthUserId(cookies)

                                wv.evaluateJavascript(AIRBNB_SESSION_PROBE_JS) { rawProbe ->
                                    if (submitted.get()) return@evaluateJavascript
                                    val probe = decodeAirbnbJsJson(rawProbe) ?: return@evaluateJavascript
                                    val hasLoginForm = probe.optBoolean("hasLoginForm", false)
                                    val isChallenge = probe.optBoolean("isChallenge", false)
                                    if (hasLoginForm || isChallenge) {
                                        if (hasLoginForm) {
                                            sawSignInPage = true
                                            statusHint = "Accedi con il tuo account Airbnb..."
                                        } else {
                                            statusHint = "Completa la verifica di sicurezza Airbnb..."
                                        }
                                        return@evaluateJavascript
                                    }

                                    val csrf = probe.optString("csrf", "").trim()
                                    val apiKey = probe.optString("apiKey", "").trim()
                                    val inboxHash = probe.optString("inboxHash", "").trim()
                                    val confirmedAuth = sawSignInPage ||
                                        !jwtUserId.isNullOrBlank() ||
                                        cookies.contains("_aat=")
                                    if (!confirmedAuth) return@evaluateJavascript

                                    if (!submitted.compareAndSet(false, true)) return@evaluateJavascript
                                    statusHint = "Sessione Airbnb acquisita..."
                                    if (BuildConfig.DEBUG) {
                                        Log.d("ConfluoWizard", "Airbnb web session captured (user_id=${jwtUserId ?: "unknown"})")
                                    }
                                    val json = JSONObject().apply {
                                        put("cookies", cookies)
                                        put("base_url", baseUrl)
                                        if (!jwtUserId.isNullOrBlank()) {
                                            put("user_id", jwtUserId)
                                        }
                                        if (apiKey.isNotBlank()) {
                                            put("api_key", apiKey)
                                        }
                                        if (csrf.isNotBlank()) {
                                            put("csrf_token", csrf)
                                        }
                                        if (inboxHash.isNotBlank()) {
                                            put("inbox_hash", inboxHash)
                                        }
                                        if (effectiveUserAgent.isNotBlank()) {
                                            put("user_agent", effectiveUserAgent)
                                        }
                                    }.toString()
                                    finishWith(json)
                                }
                            }

                            wv = WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.setSupportMultipleWindows(false)
                                effectiveUserAgent = cleanAirbnbChromeUserAgent(settings.userAgentString)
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
                                        if (!url.startsWith("http://") && !url.startsWith("https://")) {
                                            return true
                                        }
                                        val host = request.url.host
                                        if (request.isForMainFrame && !isAllowedAirbnbNavigationHost(host)) {
                                            if (BuildConfig.DEBUG) {
                                                Log.d("ConfluoWizard", "Airbnb WebView blocked navigation to $host")
                                            }
                                            return true
                                        }
                                        return false
                                    }

                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        isLoading = true
                                        trackNavigationHints(url)
                                    }

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        isLoading = false
                                        maybeCaptureSession(url)
                                    }

                                    override fun doUpdateVisitedHistory(
                                        view: WebView?,
                                        url: String?,
                                        isReload: Boolean,
                                    ) {
                                        super.doUpdateVisitedHistory(view, url, isReload)
                                        maybeCaptureSession(url)
                                    }

                                    override fun onLoadResource(view: WebView?, url: String?) {
                                        super.onLoadResource(view, url)
                                        if (!submitted.get() && url != null && url.contains("/api/v3/ViaductInboxData")) {
                                            maybeCaptureSession(view?.url)
                                        }
                                    }
                                }

                                loadUrl(AIRBNB_START_URL)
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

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

private const val VINTED_START_URL = "https://www.vinted.it/inbox"

private const val VINTED_CSRF_JS = """
(function() {
  var m = document.querySelector('meta[name="csrf-token"]');
  return m ? (m.getAttribute('content') || '') : '';
})();
"""

private val JWT_SCOPE_RE = Regex(""""scope"\s*:\s*"([^"]*)"""")
private val JWT_SUB_RE = Regex(""""(?:sub|user_id)"\s*:\s*(?:"([^"]*)"|(\d+))""")

/**
 * Extracts the authenticated user id (`sub` or `user_id`) from the `access_token_web` JWT
 * inside a Cookie header string. Returns null if no authenticated user token is present.
 */
internal fun extractVintedAccessTokenUserId(cookieHeader: String): String? {
    val token = cookieHeader.split(";")
        .map { it.trim() }
        .firstOrNull { it.startsWith("access_token_web=") }
        ?.substringAfter("=")
        ?.trim()
        ?: return null
    val parts = token.split(".")
    if (parts.size < 2) return null
    return runCatching {
        val decoded = Base64.getUrlDecoder().decode(parts[1])
        val payload = String(decoded, StandardCharsets.UTF_8)
        val scope = JWT_SCOPE_RE.find(payload)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
        if (scope == "anonymous" || scope == "guest") return null
        val match = JWT_SUB_RE.find(payload) ?: return null
        val sub = (match.groupValues[1].ifBlank { match.groupValues[2] }).trim()
        sub.takeIf { it.isNotBlank() && it != "null" && it != "0" }
    }.getOrNull()
}

private fun isVintedAuthPath(path: String): Boolean {
    val lower = path.lowercase()
    return lower.contains("/member/login") ||
        lower.contains("/member/signup") ||
        lower.contains("/member/register") ||
        lower.contains("/auth") ||
        lower.contains("/signin") ||
        lower.contains("/oauth")
}

private fun cleanChromeUserAgent(rawUa: String?): String =
    rawUa.orEmpty()
        .replace("; wv)", ")")
        .replace("; wv;", ";")
        .trim()

/**
 * Full-screen in-app WebView dialog for Vinted login.
 *
 * Loads Vinted inbox/login, lets the user authenticate (including SSO or anti-bot challenges),
 * captures the authenticated session cookies (`access_token_web`, `_vinted_fr_session`, etc.),
 * CSRF token and User-Agent, and forwards them as JSON to `@vintedbot`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VintedWebViewDialog(
    title: String = "Accedi a Vinted",
    onCapturedJson: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var isLoading by remember { mutableStateOf(true) }
    var statusHint by remember { mutableStateOf("Accedi con il tuo account Vinted...") }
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
                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.removeAllCookies(null)
                            cookieManager.flush()

                            lateinit var wv: WebView
                            var effectiveUserAgent = ""

                            fun finishWith(json: String) {
                                wv.post {
                                    wv.stopLoading()
                                    wv.loadUrl("about:blank")
                                    cookieManager.removeAllCookies(null)
                                    cookieManager.flush()
                                    onCapturedJson(json)
                                }
                            }

                            fun collectVintedCookies(baseUrl: String, currentUrl: String): String {
                                cookieManager.flush()
                                return listOf(
                                    cookieManager.getCookie(baseUrl),
                                    cookieManager.getCookie(currentUrl),
                                ).filterNotNull()
                                    .flatMap { it.split(";") }
                                    .map { it.trim() }
                                    .filter { it.contains("=") }
                                    .distinctBy { it.substringBefore("=").trim() }
                                    .joinToString("; ")
                            }

                            fun maybeCaptureSession(rawUrl: String?) {
                                if (submitted.get() || rawUrl.isNullOrBlank()) return
                                val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return
                                val host = (uri.host ?: "").lowercase()
                                val path = uri.path.orEmpty()
                                if (!uri.scheme.equals("https", ignoreCase = true) || !isVintedHost(host)) {
                                    return
                                }
                                if (isVintedAuthPath(path)) return

                                val baseUrl = "https://$host"
                                val cookies = collectVintedCookies(baseUrl, rawUrl)
                                val userId = extractVintedAccessTokenUserId(cookies) ?: return
                                if (!submitted.compareAndSet(false, true)) return

                                statusHint = "Sessione Vinted acquisita..."
                                if (BuildConfig.DEBUG) Log.d("ConfluoWizard", "Vinted session captured (user_id=$userId)")

                                wv.evaluateJavascript(VINTED_CSRF_JS) { rawCsrf ->
                                    val csrf = rawCsrf
                                        ?.trim()
                                        ?.removeSurrounding("\"")
                                        ?.takeIf { it.isNotBlank() && it != "null" }
                                        .orEmpty()
                                    val json = JSONObject().apply {
                                        put("cookies", cookies)
                                        put("base_url", baseUrl)
                                        put("user_id", userId)
                                        if (csrf.isNotBlank()) {
                                            put("csrf_token", csrf)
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
                                effectiveUserAgent = cleanChromeUserAgent(settings.userAgentString)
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
                                        if (request.isForMainFrame && !isAllowedVintedNavigationHost(host)) {
                                            return true
                                        }
                                        return false
                                    }

                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        isLoading = true
                                        maybeCaptureSession(url)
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
                                        if (!submitted.get() && url != null && url.contains("/api/v2/")) {
                                            maybeCaptureSession(view?.url)
                                        }
                                    }
                                }

                                loadUrl(VINTED_START_URL)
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

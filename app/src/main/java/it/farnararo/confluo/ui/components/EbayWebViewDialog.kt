package it.farnararo.confluo.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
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
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

private const val EBAY_WEB_INBOX_URL = "https://www.ebay.it/mesg/inbox"

/**
 * Full-screen in-app WebView dialog for eBay login.
 *
 * When [authorizeUrl] is provided, runs the OAuth 2.0 flow and intercepts `?code=...`.
 * Otherwise loads the eBay web inbox, lets the user sign in, and captures the
 * authenticated web session cookies to forward to `@ebaybot`.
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

                            fun maybeCaptureWebCookies(rawUrl: String?, cookieManager: CookieManager): Boolean {
                                if (isOAuthMode || rawUrl.isNullOrBlank()) return false
                                val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return false
                                val host = (uri.host ?: "").lowercase()
                                val path = (uri.path ?: "").lowercase()
                                if (!uri.scheme.equals("https", ignoreCase = true) || !isEbayHost(host)) return false
                                if (host.startsWith("signin.") || host.startsWith("auth.") || path.contains("signin")) {
                                    return false
                                }
                                if (!path.contains("/mesg") && !path.contains("/mye")) return false

                                val cookies = listOf(
                                    cookieManager.getCookie("https://www.ebay.it"),
                                    cookieManager.getCookie("https://mesg.ebay.it"),
                                    cookieManager.getCookie(rawUrl),
                                ).filterNotNull()
                                    .flatMap { it.split(";") }
                                    .map { it.trim() }
                                    .filter { it.contains("=") }
                                    .distinctBy { it.substringBefore("=").trim() }
                                    .joinToString("; ")

                                val hasSession = cookies.contains("s=") ||
                                    cookies.contains("nonsession=") ||
                                    cookies.contains("ebay=")
                                if (!hasSession || cookies.length < 20) return false
                                if (!submitted.compareAndSet(false, true)) return true
                                statusHint = "Sessione eBay acquisita..."
                                val baseUrl = "${uri.scheme ?: "https"}://${uri.host ?: "www.ebay.it"}"
                                val json = JSONObject().apply {
                                    put("cookies", cookies)
                                    put("base_url", baseUrl)
                                }.toString()
                                finishWith(json)
                                return true
                            }

                            fun handleCallbackUrl(rawUrl: String?): Boolean {
                                if (rawUrl.isNullOrBlank()) return false
                                if (!isOAuthMode) {
                                    return maybeCaptureWebCookies(rawUrl, cookieManager)
                                }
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
                                        if (handleCallbackUrl(url)) return true
                                        return !url.startsWith("http://") && !url.startsWith("https://")
                                    }

                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        isLoading = true
                                        handleCallbackUrl(url)
                                    }

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        isLoading = false
                                        handleCallbackUrl(url)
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

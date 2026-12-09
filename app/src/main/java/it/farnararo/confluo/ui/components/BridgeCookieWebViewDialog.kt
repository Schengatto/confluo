package it.farnararo.confluo.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoPrimary
import it.farnararo.confluo.ui.theme.ConfluoSurface
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import it.farnararo.confluo.ui.theme.ConfluoTextSecondary
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

private const val LINKEDIN_LOGIN_URL = "https://www.linkedin.com/login"
private const val LINKEDIN_DESKTOP_SAFARI_UA =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"

private val LINKEDIN_HIDE_SSO_JS = """
    (function () {
      if (window.__confluoHideLinkedInSSO) return;
      window.__confluoHideLinkedInSSO = true;
      function hideSSO() {
        if (!/^\/(login|checkpoint|uas)/.test(location.pathname)) return;
        var starts = Array.from(document.querySelectorAll('iframe[src*="accounts.google.com/gsi"]')).concat(
          Array.from(document.querySelectorAll('button')).filter(function (b) {
            return b.textContent.length < 60 && /\b(apple|passkey)\b/i.test(b.textContent);
          })
        );
        starts.forEach(function (start) {
          var box = start;
          while (box.parentElement && !box.parentElement.querySelector('input')) box = box.parentElement;
          if (!box.parentElement || box.style.display === 'none') return;
          box.style.setProperty('display', 'none', 'important');
          var divider = box.nextElementSibling;
          if (divider && !divider.querySelector('input') && divider.textContent.trim().toLowerCase() === 'or') {
            divider.style.setProperty('display', 'none', 'important');
          }
        });
      }
      hideSSO();
      new MutationObserver(hideSSO).observe(document.documentElement, { childList: true, subtree: true });
    })();
""".trimIndent()

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BridgeCookieWebViewDialog(
    title: String = "Accedi a LinkedIn",
    onCapturedJson: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var isLoading by remember { mutableStateOf(true) }
    var statusHint by remember { mutableStateOf("Accedi con il tuo account LinkedIn") }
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
                            var currentUrl = LINKEDIN_LOGIN_URL
                            var capturedXLiTrack: String? = null
                            var capturedXLiPageInstance: String? = null

                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.removeAllCookies(null)
                            cookieManager.flush()

                            lateinit var wv: WebView

                            fun tryCompleteIfReady() {
                                if (submitted.get()) return
                                val onFeed = currentUrl.startsWith("https://www.linkedin.com/feed") ||
                                    currentUrl.startsWith("https://www.linkedin.com/mynetwork") ||
                                    currentUrl.startsWith("https://www.linkedin.com/messaging")
                                if (!onFeed) return

                                val cookies = cookieManager.getCookie("https://www.linkedin.com").orEmpty()
                                val hasJSession = cookies.contains("JSESSIONID=")
                                val hasLiAt = cookies.contains("li_at=")
                                val track = capturedXLiTrack
                                val pageInstance = capturedXLiPageInstance
                                Log.d(
                                    "ConfluoWizard",
                                    "WebView check url=$currentUrl jsession=$hasJSession liAt=$hasLiAt track=${track != null} pageInst=${pageInstance != null}",
                                )
                                if (!hasJSession || !hasLiAt || track == null || pageInstance == null) {
                                    if (hasJSession && hasLiAt) {
                                        statusHint = "Completamento sessione LinkedIn..."
                                    }
                                    return
                                }

                                if (!submitted.compareAndSet(false, true)) return
                                val payload = JSONObject().apply {
                                    put("fi.mau.linkedin.login.cookie_header", cookies)
                                    put("fi.mau.linkedin.login.x_li_track", track)
                                    put("fi.mau.linkedin.login.x_li_page_instance", pageInstance)
                                    put("fi.mau.linkedin.login.header.user-agent", LINKEDIN_DESKTOP_SAFARI_UA)
                                }.toString()

                                wv.stopLoading()
                                wv.loadUrl("about:blank")
                                cookieManager.removeAllCookies(null)
                                cookieManager.flush()
                                onCapturedJson(payload)
                            }

                            wv = WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                settings.apply {
                                    javaScriptEnabled = true
                                    javaScriptCanOpenWindowsAutomatically = true
                                    domStorageEnabled = true
                                    databaseEnabled = false
                                    allowContentAccess = true
                                    useWideViewPort = true
                                    loadWithOverviewMode = false
                                    userAgentString = LINKEDIN_DESKTOP_SAFARI_UA
                                }
                                cookieManager.setAcceptThirdPartyCookies(this, true)
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        super.onPageStarted(view, url, favicon)
                                        isLoading = true
                                        if (!url.isNullOrBlank()) {
                                            currentUrl = url
                                        }
                                        view.evaluateJavascript(LINKEDIN_HIDE_SSO_JS, null)
                                    }

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        super.onPageFinished(view, url)
                                        isLoading = false
                                        if (!url.isNullOrBlank()) {
                                            currentUrl = url
                                        }
                                        view.evaluateJavascript(LINKEDIN_HIDE_SSO_JS, null)
                                        tryCompleteIfReady()
                                    }

                                    override fun doUpdateVisitedHistory(
                                        view: WebView,
                                        url: String?,
                                        isReload: Boolean,
                                    ) {
                                        super.doUpdateVisitedHistory(view, url, isReload)
                                        if (!url.isNullOrBlank()) {
                                            currentUrl = url
                                        }
                                        tryCompleteIfReady()
                                    }

                                    override fun shouldInterceptRequest(
                                        view: WebView,
                                        request: WebResourceRequest,
                                    ): WebResourceResponse? {
                                        val host = request.url.host?.lowercase().orEmpty()
                                        if (host == "www.linkedin.com" || host.endsWith(".linkedin.com")) {
                                            val headers = request.requestHeaders
                                            val track = headers.entries
                                                .firstOrNull { it.key.equals("X-LI-Track", ignoreCase = true) }
                                                ?.value
                                            if (!track.isNullOrBlank() && track.contains("clientVersion")) {
                                                capturedXLiTrack = track
                                            }
                                            val pageInstance = headers.entries
                                                .firstOrNull { it.key.equals("X-LI-Page-Instance", ignoreCase = true) }
                                                ?.value
                                            if (!pageInstance.isNullOrBlank() && pageInstance.contains("urn:li:page")) {
                                                capturedXLiPageInstance = pageInstance
                                            }
                                            if (capturedXLiTrack != null && capturedXLiPageInstance != null) {
                                                view.post { tryCompleteIfReady() }
                                            }
                                        }
                                        return super.shouldInterceptRequest(view, request)
                                    }
                                }
                                loadUrl(LINKEDIN_LOGIN_URL)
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

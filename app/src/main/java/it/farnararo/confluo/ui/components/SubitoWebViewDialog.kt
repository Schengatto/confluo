package it.farnararo.confluo.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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

private const val SUBITO_ENTRY_URL = "https://www.subito.it/"

/**
 * Subito usa DataDome: una navigazione automatica troppo rapida o ripetuta viene presa per un bot e
 * blocca l'account. Pause di qualche secondo, con un po' di variazione, e al massimo due tentativi.
 */
private const val HOME_NAV_DELAY_MS = 3_500L
private const val CHAT_NAV_DELAY_MS = 3_000L
private const val MAX_AUTO_NAV = 2

private fun humanDelayMs(base: Long): Long = base + kotlin.random.Random.nextLong(0L, 1_500L)
private const val SUBITO_CHAT_URL = "https://areariservata.subito.it/chat"

private val SUBITO_CAPTURE_JS = """
    (function () {
      if (window.__confluoSubitoHooked) return;
      window.__confluoSubitoHooked = true;

      function emit(apiKey, token, userId) {
        if (!apiKey || !token) return;
        try {
          if (window.ConfluoSubitoBridge && window.ConfluoSubitoBridge.onCredentials) {
            window.ConfluoSubitoBridge.onCredentials(String(apiKey), String(token), String(userId || ''));
          }
        } catch (e) {}
      }

      var OrigWS = window.WebSocket;
      if (OrigWS) {
        window.WebSocket = function (url, protocols) {
          try {
            var u = new URL(String(url));
            if (u.hostname.indexOf('stream-io-api.com') !== -1) {
              var apiKey = u.searchParams.get('api_key') || '';
              var rawJson = u.searchParams.get('json');
              var token = u.searchParams.get('authorization') || '';
              var userId = u.searchParams.get('user_id') || '';
              if (rawJson) {
                var parsed = JSON.parse(rawJson);
                token = token || parsed.user_token || parsed.token || '';
                userId = userId || (parsed.user_details && parsed.user_details.id) || parsed.user_id || '';
              }
              emit(apiKey, token, userId);
            }
          } catch (e) {}
          return protocols !== undefined ? new OrigWS(url, protocols) : new OrigWS(url);
        };
        window.WebSocket.prototype = OrigWS.prototype;
      }

      var origFetch = window.fetch;
      if (origFetch) {
        window.fetch = function (input, init) {
          try {
            var urlStr = typeof input === 'string' ? input : (input && input.url) || '';
            var u = new URL(urlStr, location.href);
            if (u.hostname.indexOf('stream-io-api.com') !== -1) {
              var headers = (init && init.headers) || (input && input.headers) || {};
              var auth = '';
              if (typeof headers.get === 'function') {
                auth = headers.get('Authorization') || headers.get('authorization') || '';
              } else {
                auth = headers.Authorization || headers.authorization || '';
              }
              auth = String(auth).replace(/^Bearer\s+/i, '').trim();
              emit(u.searchParams.get('api_key') || '', auth, u.searchParams.get('user_id') || '');
            }
          } catch (e) {}
          return origFetch.apply(this, arguments).then(function (resp) {
            try {
              var respUrl = resp && resp.url ? resp.url : '';
              if (respUrl.indexOf('hades.subito.it') !== -1 && respUrl.indexOf('chat') !== -1) {
                resp.clone().json().then(function (data) {
                  if (data && (data.token || data.jwt)) {
                    emit(data.api_key || data.apiKey || '', data.token || data.jwt || '', data.user_id || data.userId || '');
                  }
                }).catch(function () {});
              }
            } catch (e) {}
            return resp;
          });
        };
      }
    })();
""".trimIndent()

private fun subitoUrlHost(url: String?): String? =
    url?.let { runCatching { Uri.parse(it).host }.getOrNull() }

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SubitoWebViewDialog(
    title: String = "Accedi a Subito.it",
    onCapturedJson: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var isLoading by remember { mutableStateOf(true) }
    var statusHint by remember { mutableStateOf("Inizializzazione Subito.it...") }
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
                            var sawLoginPage = false
                            var homeAutoNavCount = 0
                            var chatRedirectCount = 0
                            var pendingAutoNav: Runnable? = null
                            // onPageFinished e doUpdateVisitedHistory arrivano entrambi per la stessa pagina:
                            // la navigazione automatica parte una volta sola per URL.
                            var lastAutoNavUrl: String? = null
                            var challengeSeen = false
                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.removeAllCookies(null)
                            cookieManager.flush()

                            lateinit var wv: WebView

                            fun completeWithCredentials(
                                apiKey: String,
                                rawToken: String,
                                userId: String,
                            ) {
                                val cleanApiKey = apiKey.trim()
                                val cleanToken = rawToken.removePrefix("Bearer ").trim()
                                val cleanUserId = userId.trim()
                                if (cleanApiKey.isBlank() || cleanToken.count { it == '.' } < 2) {
                                    return
                                }
                                if (!submitted.compareAndSet(false, true)) return

                                val areaCookies = cookieManager.getCookie("https://areariservata.subito.it").orEmpty()
                                val wwwCookies = cookieManager.getCookie("https://www.subito.it").orEmpty()
                                val cookies = listOf(areaCookies, wwwCookies)
                                    .filter { it.isNotBlank() }
                                    .joinToString("; ")

                                val payload = JSONObject().apply {
                                    put("api_key", cleanApiKey)
                                    put("token", cleanToken)
                                    if (cleanUserId.isNotBlank()) {
                                        put("user_id", cleanUserId)
                                    }
                                    if (cookies.isNotBlank()) {
                                        put("cookies", cookies)
                                    }
                                }.toString()

                                if (BuildConfig.DEBUG) Log.d("ConfluoWizard", "Subito Stream credentials captured")
                                wv.post {
                                    wv.stopLoading()
                                    wv.loadUrl("about:blank")
                                    cookieManager.removeAllCookies(null)
                                    cookieManager.flush()
                                    onCapturedJson(payload)
                                }
                            }

                            // The interface is visible to every frame of every page: only accept calls
                            // while the top-level page is Subito (checked on the UI thread, where
                            // WebView.getUrl() may be read).
                            val jsBridge = object {
                                @JavascriptInterface
                                fun onCredentials(apiKey: String?, token: String?, userId: String?) {
                                    wv.post {
                                        if (!isSubitoHost(subitoUrlHost(wv.url))) return@post
                                        completeWithCredentials(
                                            apiKey.orEmpty(),
                                            token.orEmpty(),
                                            userId.orEmpty(),
                                        )
                                    }
                                }
                            }

                            fun injectCaptureScript(view: WebView, url: String?) {
                                if (isSubitoHost(subitoUrlHost(url))) {
                                    view.evaluateJavascript(SUBITO_CAPTURE_JS, null)
                                }
                            }

                            fun scheduleAutoNav(delayMs: Long, action: () -> Unit) {
                                pendingAutoNav?.let { wv.removeCallbacks(it) }
                                val task = Runnable {
                                    if (!submitted.get()) action()
                                }
                                pendingAutoNav = task
                                wv.postDelayed(task, delayMs)
                            }

                            fun handleNavigationUrl(view: WebView, url: String?) {
                                val lowerUrl = url.orEmpty().lowercase()
                                val isChatPage = lowerUrl.contains("areariservata.subito.it/chat") ||
                                    lowerUrl.contains("subito.it/messaggi")
                                val isAuthOrLoginPage = lowerUrl.contains("areariservata.subito.it/login") ||
                                    lowerUrl.contains("/login") ||
                                    lowerUrl.contains("auth.subito.it") ||
                                    lowerUrl.contains("sso.subito.it") ||
                                    lowerUrl.contains("signin") ||
                                    lowerUrl.contains("oauth") ||
                                    lowerUrl.contains("callback") ||
                                    lowerUrl.contains("accounts.google") ||
                                    lowerUrl.contains("appleid.apple")
                                val isHomePage = lowerUrl == "https://www.subito.it/" ||
                                    lowerUrl == "https://www.subito.it" ||
                                    lowerUrl.startsWith("https://www.subito.it/?")
                                val isSubitoLandingAfterLogin = sawLoginPage &&
                                    lowerUrl.contains("subito.it") &&
                                    !isChatPage &&
                                    !isAuthOrLoginPage

                                // DataDome (anti-bot di Subito): niente navigazione automatica finché l'utente
                                // non ha completato la verifica, altrimenti il blocco si aggrava.
                                if (lowerUrl.contains("captcha-delivery.com") || lowerUrl.contains("datadome")) {
                                    challengeSeen = true
                                    pendingAutoNav?.let { view.removeCallbacks(it) }
                                    pendingAutoNav = null
                                    statusHint = "Completa la verifica di Subito.it, poi continua tu"
                                    return
                                }
                                val autoNavAllowed = !challengeSeen && lowerUrl != lastAutoNavUrl

                                when {
                                    isChatPage -> {
                                        statusHint = "Lettura sessione chat Subito.it..."
                                    }
                                    isAuthOrLoginPage -> {
                                        sawLoginPage = true
                                        statusHint = "Accedi al tuo account Subito.it"
                                    }
                                    isSubitoLandingAfterLogin && !submitted.get() && chatRedirectCount < MAX_AUTO_NAV &&
                                        autoNavAllowed -> {
                                        chatRedirectCount += 1
                                        lastAutoNavUrl = lowerUrl
                                        statusHint = "Apertura chat Subito.it..."
                                        scheduleAutoNav(humanDelayMs(CHAT_NAV_DELAY_MS)) {
                                            view.loadUrl(SUBITO_CHAT_URL)
                                        }
                                    }
                                    isHomePage && !submitted.get() && homeAutoNavCount < MAX_AUTO_NAV && autoNavAllowed -> {
                                        homeAutoNavCount += 1
                                        lastAutoNavUrl = lowerUrl
                                        statusHint = "Apertura accesso Subito.it..."
                                        scheduleAutoNav(humanDelayMs(HOME_NAV_DELAY_MS)) {
                                            view.evaluateJavascript(
                                                """
                                                (function() {
                                                  var loginLink = document.querySelector('a[href*="areariservata.subito.it/login"], a[href*="/login"]');
                                                  if (loginLink) { loginLink.click(); return; }
                                                  var candidates = document.querySelectorAll('a, button');
                                                  for (var i = 0; i < candidates.length; i++) {
                                                    var t = (candidates[i].innerText || '').trim().toLowerCase();
                                                    if (t === 'accedi' || t === 'accedi o registrati') {
                                                      candidates[i].click();
                                                      return;
                                                    }
                                                  }
                                                  window.location.href = '$SUBITO_CHAT_URL';
                                                })();
                                                """.trimIndent(),
                                                null,
                                            )
                                        }
                                    }
                                }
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
                                }
                                cookieManager.setAcceptThirdPartyCookies(this, true)
                                addJavascriptInterface(jsBridge, "ConfluoSubitoBridge")
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView,
                                        request: WebResourceRequest,
                                    ): Boolean {
                                        if (!request.isForMainFrame) return false
                                        val target = request.url
                                        val scheme = target.scheme?.lowercase()
                                        if (scheme != "https" && scheme != "http") return true
                                        if (isAllowedSubitoNavigationHost(target.host)) return false
                                        // Keep the login (and the credentials bridge) on Subito and its SSO providers.
                                        if (BuildConfig.DEBUG) Log.d("ConfluoWizard", "Subito WebView blocked navigation to ${target.host}")
                                        statusHint = "Pagina esterna bloccata: ${target.host.orEmpty()}"
                                        return true
                                    }

                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        super.onPageStarted(view, url, favicon)
                                        pendingAutoNav?.let { view.removeCallbacks(it) }
                                        pendingAutoNav = null
                                        isLoading = true
                                        injectCaptureScript(view, url)
                                    }

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        super.onPageFinished(view, url)
                                        isLoading = false
                                        injectCaptureScript(view, url)
                                        handleNavigationUrl(view, url)
                                    }

                                    override fun doUpdateVisitedHistory(
                                        view: WebView,
                                        url: String?,
                                        isReload: Boolean,
                                    ) {
                                        super.doUpdateVisitedHistory(view, url, isReload)
                                        handleNavigationUrl(view, url)
                                    }

                                    override fun shouldInterceptRequest(
                                        view: WebView,
                                        request: WebResourceRequest,
                                    ): WebResourceResponse? {
                                        val uri: Uri = request.url
                                        val host = uri.host?.lowercase().orEmpty()
                                        if (hostMatchesDomain(host, "stream-io-api.com")) {
                                            val apiKey = uri.getQueryParameter("api_key").orEmpty()
                                            val userId = uri.getQueryParameter("user_id").orEmpty()
                                            val auth = request.requestHeaders.entries
                                                .firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
                                                ?.value
                                                .orEmpty()
                                            if (apiKey.isNotBlank() && auth.isNotBlank()) {
                                                completeWithCredentials(apiKey, auth, userId)
                                            }
                                        }
                                        return super.shouldInterceptRequest(view, request)
                                    }
                                }
                                loadUrl(SUBITO_ENTRY_URL)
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

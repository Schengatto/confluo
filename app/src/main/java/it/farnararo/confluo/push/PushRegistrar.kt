package it.farnararo.confluo.push

import android.content.Context
import android.util.Log
import it.farnararo.confluo.BuildConfig
import it.farnararo.confluo.ConfluoApp
import kotlinx.coroutines.launch
import org.unifiedpush.android.connector.UnifiedPush
import java.net.URI

/**
 * Collega UnifiedPush (distributore sul telefono, es. l'app ntfy) al pusher Matrix sul homeserver.
 *
 * Flusso: [register] chiede un endpoint al distributore → [ConfluoPushService.onNewEndpoint]
 * → [syncPusher] registra sul homeserver un pusher con pushkey = endpoint e url = gateway Matrix
 * (ntfy espone il gateway su /_matrix/push/v1/notify). Synapse notifica il gateway, il gateway
 * inoltra all'endpoint, il distributore sveglia [ConfluoPushService].
 */
object PushRegistrar {
    private const val TAG = "ConfluoPush"
    private const val NTFY_PACKAGE = "io.heckel.ntfy"
    const val MATRIX_GATEWAY_PATH = "/_matrix/push/v1/notify"

    /** Distributori UnifiedPush installati, esclusa l'app stessa. */
    fun distributors(context: Context): List<String> =
        UnifiedPush.getDistributors(context).filter { it != context.packageName }

    /** True se è disponibile UnifiedPush oppure Firebase Cloud Messaging. */
    fun hasInstantPushProvider(context: Context): Boolean =
        distributors(context).isNotEmpty() || FcmPushHelper.isAvailable(context)

    /** Avvia la registrazione (UnifiedPush se presente, altrimenti FCM via Sygnal). */
    fun register(context: Context): Boolean {
        val available = distributors(context)
        if (available.isNotEmpty()) {
            val current = UnifiedPush.getAckDistributor(context)
            if (current == null || current !in available) {
                UnifiedPush.saveDistributor(context, available.firstOrNull { it == NTFY_PACKAGE } ?: available.first())
            }
            UnifiedPush.register(context, messageForDistributor = "Confluo")
            return true
        }
        if (FcmPushHelper.isAvailable(context)) {
            val app = context.applicationContext as? ConfluoApp ?: return false
            FcmPushHelper.fetchToken(context) { token ->
                app.appScope.launch { onFcmToken(app, token) }
            }
            return true
        }
        return false
    }

    /** Salva il token FCM ricevuto e aggiorna il pusher su Synapse verso Sygnal. */
    suspend fun onFcmToken(app: ConfluoApp, token: String) {
        val store = app.sessionStore
        val old = store.pushSettings().endpoint
        if (old.isNotBlank() && old != token) {
            ensureSession(app)
            app.matrixManager.unregisterPusher(old)
                .onFailure { Log.w(TAG, "Failed to remove old pusher", it) }
        }
        store.setPushEndpoint(token)
        syncPusher(app)
    }

    /** Ripristina la sessione Matrix se non è in memoria (es. servizio avviato a freddo). */
    suspend fun ensureSession(app: ConfluoApp): Boolean {
        val manager = app.matrixManager
        return manager.isLoggedIn.value || manager.tryRestoreSession()
    }

    /** Toglie la registrazione UnifiedPush e il pusher dal homeserver (se il client è connesso). */
    suspend fun unregister(app: ConfluoApp) {
        val settings = app.sessionStore.pushSettings()
        if (settings.endpoint.isNotBlank()) {
            app.matrixManager.unregisterPusher(settings.endpoint)
        }
        runCatching { UnifiedPush.unregister(app) }
        app.sessionStore.setPushEndpoint(null)
        app.sessionStore.setRegisteredGateway(null)
    }

    /** Gateway Matrix da usare: override manuale, host dell'endpoint UnifiedPush, oppure Sygnal per FCM. */
    fun gatewayFor(endpoint: String, override: String): String? {
        if (override.isNotBlank()) {
            val trimmed = override.trim().removeSuffix("/")
            return if (trimmed.endsWith(MATRIX_GATEWAY_PATH)) trimmed else trimmed + MATRIX_GATEWAY_PATH
        }
        if (!endpoint.startsWith("http://") && !endpoint.startsWith("https://")) {
            return BuildConfig.SYGNAL_GATEWAY_URL
        }
        return runCatching {
            val uri = URI(endpoint)
            val port = if (uri.port == -1) "" else ":${uri.port}"
            "${uri.scheme}://${uri.host}$port$MATRIX_GATEWAY_PATH"
        }.getOrNull()
    }

    /** Registra (o aggiorna) il pusher sul homeserver con l'endpoint salvato. */
    suspend fun syncPusher(app: ConfluoApp) {
        val settings = app.sessionStore.pushSettings()
        if (!settings.enabled || settings.endpoint.isBlank()) return
        val manager = app.matrixManager
        if (!manager.isLoggedIn.value && !manager.tryRestoreSession()) return
        val gateway = gatewayFor(settings.endpoint, settings.gatewayUrl) ?: return
        manager.registerPusher(settings.endpoint, gateway)
            .onSuccess { app.sessionStore.setRegisteredGateway(gateway) }
            .onFailure {
                Log.w(TAG, "Registrazione pusher fallita", it)
                app.sessionStore.setRegisteredGateway(null)
            }
    }
}

package it.farnararo.confluo.push

import android.content.Context
import android.util.Log
import it.farnararo.confluo.BuildConfig
import it.farnararo.confluo.ConfluoApp
import kotlinx.coroutines.launch

/**
 * Collega Firebase Cloud Messaging (FCM) al pusher Matrix sul homeserver tramite Sygnal.
 *
 * Flusso: [register] ottiene il token FCM → [onFcmToken] lo salva e chiama [syncPusher] →
 * Synapse invia sveglie silenziose (`event_id_only`) al gateway Sygnal → FCM sveglia
 * [ConfluoFcmService], che lancia [PushSyncWorker.runNow] per leggere i messaggi dal homeserver.
 */
object PushRegistrar {
    private const val TAG = "ConfluoPush"
    const val MATRIX_GATEWAY_PATH = "/_matrix/push/v1/notify"

    /** True se [endpoint] è un vecchio URL UnifiedPush (da sostituire con il token FCM). */
    fun isLegacyUnifiedPushEndpoint(endpoint: String): Boolean =
        endpoint.startsWith("http://") || endpoint.startsWith("https://")

    /** True se Firebase Cloud Messaging è disponibile in questa build e su questo dispositivo. */
    fun hasInstantPushProvider(context: Context): Boolean = FcmPushHelper.isAvailable(context)

    /** Avvia la registrazione FCM verso Sygnal. */
    fun register(context: Context): Boolean {
        if (!FcmPushHelper.isAvailable(context)) return false
        val app = context.applicationContext as? ConfluoApp ?: return false
        FcmPushHelper.fetchToken(context) { token ->
            app.appScope.launch { onFcmToken(app, token) }
        }
        return true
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

    /** Toglie il pusher dal homeserver (se il client è connesso) e azzera lo stato locale. */
    suspend fun unregister(app: ConfluoApp) {
        val settings = app.sessionStore.pushSettings()
        if (settings.endpoint.isNotBlank()) {
            app.matrixManager.unregisterPusher(settings.endpoint)
        }
        app.sessionStore.setPushEndpoint(null)
        app.sessionStore.setRegisteredGateway(null)
    }

    /** Gateway Matrix Sygnal da usare: override manuale o default di build. */
    fun gatewayFor(override: String): String {
        if (override.isNotBlank()) {
            val trimmed = override.trim().removeSuffix("/")
            return if (trimmed.endsWith(MATRIX_GATEWAY_PATH)) trimmed else trimmed + MATRIX_GATEWAY_PATH
        }
        return BuildConfig.SYGNAL_GATEWAY_URL
    }

    /** Registra (o aggiorna) il pusher sul homeserver con il token FCM salvato. */
    suspend fun syncPusher(app: ConfluoApp) {
        val settings = app.sessionStore.pushSettings()
        if (!settings.enabled || settings.endpoint.isBlank() || isLegacyUnifiedPushEndpoint(settings.endpoint)) return
        val manager = app.matrixManager
        if (!manager.isLoggedIn.value && !manager.tryRestoreSession()) return
        val gateway = gatewayFor(settings.gatewayUrl)
        manager.registerPusher(settings.endpoint, gateway)
            .onSuccess { app.sessionStore.setRegisteredGateway(gateway) }
            .onFailure {
                Log.w(TAG, "Registrazione pusher fallita", it)
                app.sessionStore.setRegisteredGateway(null)
            }
    }
}

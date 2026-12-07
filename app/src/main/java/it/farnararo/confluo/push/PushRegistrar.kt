package it.farnararo.confluo.push

import android.content.Context
import android.util.Log
import it.farnararo.confluo.ConfluoApp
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

    /** Distributori installati, esclusa l'app stessa. */
    fun distributors(context: Context): List<String> =
        UnifiedPush.getDistributors(context).filter { it != context.packageName }

    /** Avvia la registrazione. Ritorna false se sul telefono non c'è nessun distributore UnifiedPush. */
    fun register(context: Context): Boolean {
        val available = distributors(context)
        if (available.isEmpty()) return false
        val current = UnifiedPush.getAckDistributor(context)
        if (current == null || current !in available) {
            UnifiedPush.saveDistributor(context, available.firstOrNull { it == NTFY_PACKAGE } ?: available.first())
        }
        UnifiedPush.register(context, messageForDistributor = "Confluo")
        return true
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

    /** Gateway Matrix da usare: quello scelto a mano, altrimenti lo stesso host dell'endpoint. */
    fun gatewayFor(endpoint: String, override: String): String? {
        if (override.isNotBlank()) {
            val trimmed = override.trim().removeSuffix("/")
            return if (trimmed.endsWith(MATRIX_GATEWAY_PATH)) trimmed else trimmed + MATRIX_GATEWAY_PATH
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

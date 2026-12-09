package it.farnararo.confluo.push

import android.util.Log
import it.farnararo.confluo.ConfluoApp
import kotlinx.coroutines.launch
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/** Riceve gli eventi dal distributore UnifiedPush (endpoint nuovi e notifiche push). */
class ConfluoPushService : PushService() {

    private val app: ConfluoApp get() = application as ConfluoApp

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        app.appScope.launch {
            val store = app.sessionStore
            val old = store.pushSettings().endpoint
            if (old.isNotBlank() && old != endpoint.url) {
                // A freddo il client non è ancora in memoria: senza sessione il vecchio pusher
                // resterebbe registrato sul homeserver.
                PushRegistrar.ensureSession(app)
                app.matrixManager.unregisterPusher(old)
                    .onFailure { Log.w(TAG, "Failed to remove old pusher", it) }
            }
            store.setPushEndpoint(endpoint.url)
            PushRegistrar.syncPusher(app)
        }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        // Il payload del gateway Matrix (formato event_id_only) contiene solo room_id ed event_id:
        // il contenuto lo leggiamo dal homeserver con lo stesso controllo del polling.
        PushSyncWorker.runNow(this)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        Log.w(TAG, "Registrazione UnifiedPush fallita: $reason")
        app.appScope.launch {
            app.sessionStore.setPushEndpoint(null)
            app.sessionStore.setRegisteredGateway(null)
        }
    }

    override fun onUnregistered(instance: String) {
        app.appScope.launch {
            val endpoint = app.sessionStore.pushSettings().endpoint
            if (endpoint.isNotBlank()) {
                PushRegistrar.ensureSession(app)
                app.matrixManager.unregisterPusher(endpoint)
            }
            app.sessionStore.setPushEndpoint(null)
            app.sessionStore.setRegisteredGateway(null)
        }
    }

    private companion object {
        const val TAG = "ConfluoPush"
    }
}

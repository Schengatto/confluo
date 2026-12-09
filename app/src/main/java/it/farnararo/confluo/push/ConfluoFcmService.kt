package it.farnararo.confluo.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import it.farnararo.confluo.ConfluoApp
import kotlinx.coroutines.launch

/** Riceve token e notifiche silenziose (event_id_only) da Firebase Cloud Messaging via Sygnal. */
class ConfluoFcmService : FirebaseMessagingService() {

    private val app: ConfluoApp get() = application as ConfluoApp

    override fun onNewToken(token: String) {
        if (token.isBlank()) return
        app.appScope.launch {
            if (PushRegistrar.distributors(app).isEmpty()) {
                PushRegistrar.onFcmToken(app, token)
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        PushSyncWorker.runNow(this)
    }
}

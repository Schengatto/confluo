package it.farnararo.confluo.push

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import it.farnararo.confluo.ConfluoApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/**
 * Servizio in primo piano opzionale ("Modalità sempre connessa") per ricevere notifiche
 * istantanee senza server esterni (né Sygnal né ntfy).
 *
 * Da Android 15 un servizio `dataSync` ha un limite di tempo (6 ore al giorno): allo scadere
 * [onTimeout] lo ferma in modo pulito e si torna al polling con WorkManager. Se il sistema non
 * permette di riavviarlo in primo piano (app in background) si degrada allo stesso modo.
 */
class ConfluoSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app: ConfluoApp get() = application as ConfluoApp
    private var started = false

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        if (!enterForeground()) {
            fallBackToPolling("startForeground not allowed")
            return
        }
        started = true
        isRunning = true

        serviceScope.launch {
            val manager = app.matrixManager
            if (!manager.isLoggedIn.value && !manager.tryRestoreSession()) {
                stopSelf()
                return@launch
            }
            // Un worker in background potrebbe aver messo in pausa la sync.
            manager.resumeSyncIfPaused()
            manager.rooms
                .debounce(1000L)
                .collect {
                    NotificationHelper.notifyIfNewUnread(app)
                }
        }
    }

    private fun enterForeground(): Boolean {
        val notification = NotificationHelper.buildForegroundSyncNotification(this)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NotificationHelper.FOREGROUND_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NotificationHelper.FOREGROUND_NOTIFICATION_ID, notification)
            }
            true
        } catch (err: Exception) {
            // API 31+: ForegroundServiceStartNotAllowedException (avvio dal background o tempo
            // dataSync esaurito). Non deve mai far crashare l'app.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && err is ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "Foreground service start not allowed", err)
                false
            } else if (err is SecurityException || err is IllegalStateException) {
                Log.w(TAG, "Foreground service start failed", err)
                false
            } else {
                throw err
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        if (started) START_STICKY else START_NOT_STICKY

    /** API 35+: tempo massimo per i servizi `dataSync` esaurito. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "dataSync foreground time limit reached, switching to background polling")
        stopForegroundAndFallBack()
    }

    /** API 34: chiamato solo per i servizi `shortService`, gestito per completezza. */
    override fun onTimeout(startId: Int) {
        stopForegroundAndFallBack()
    }

    private fun stopForegroundAndFallBack() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        fallBackToPolling("timeout")
    }

    private fun fallBackToPolling(reason: String) {
        Log.i(TAG, "Always-connected mode unavailable ($reason): using periodic polling")
        PushSyncWorker.schedule(applicationContext)
        isRunning = false
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "ConfluoSync"

        /** True mentre il servizio è in primo piano. */
        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * Avvia il servizio. Restituisce false se Android non permette di avviarlo ora
         * (es. app in background su API 31+): in quel caso resta attivo il polling periodico.
         */
        fun start(context: Context): Boolean {
            val intent = Intent(context, ConfluoSyncService::class.java)
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (err: Exception) {
                val notAllowed = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && err is ForegroundServiceStartNotAllowedException) ||
                    err is IllegalStateException
                if (!notAllowed) throw err
                Log.w(TAG, "Cannot start always-connected service now, using polling", err)
                PushSyncWorker.schedule(context.applicationContext)
                false
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConfluoSyncService::class.java))
        }
    }
}

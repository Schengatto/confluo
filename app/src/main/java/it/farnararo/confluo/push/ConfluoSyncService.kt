package it.farnararo.confluo.push

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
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
 */
class ConfluoSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app: ConfluoApp get() = application as ConfluoApp

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        val notification = NotificationHelper.buildForegroundSyncNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NotificationHelper.FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NotificationHelper.FOREGROUND_NOTIFICATION_ID, notification)
        }

        serviceScope.launch {
            val manager = app.matrixManager
            if (!manager.isLoggedIn.value && !manager.tryRestoreSession()) {
                stopSelf()
                return@launch
            }
            manager.rooms
                .debounce(1000L)
                .collect {
                    NotificationHelper.notifyIfNewUnread(app)
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, ConfluoSyncService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConfluoSyncService::class.java))
        }
    }
}

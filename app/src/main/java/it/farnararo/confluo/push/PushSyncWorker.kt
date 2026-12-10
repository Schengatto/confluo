package it.farnararo.confluo.push

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import it.farnararo.confluo.ConfluoApp
import it.farnararo.confluo.widget.InboxWidgetUpdater
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class PushSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ConfluoApp ?: return Result.failure()
        val manager = app.matrixManager
        val fromPush = inputData.getBoolean(KEY_FROM_PUSH, false)

        // La sync l'avviamo noi se la sessione non era in memoria o se era stata messa in pausa.
        val startedSyncHere = if (!manager.isLoggedIn.value) {
            if (!manager.tryRestoreSession()) return Result.success()
            true
        } else {
            manager.resumeSyncIfPaused()
        }

        try {
            if (startedSyncHere || fromPush) {
                // Il push arriva prima che la sync abbia aggiornato la lista stanze: aspetta
                // il primo aggiornamento dal server invece di un ritardo fisso.
                val fresh = manager.awaitFreshRooms(FRESH_ROOMS_TIMEOUT_MS)
                if (!fresh) Log.i(TAG, "Room list not refreshed within timeout, using current state")
            }
            NotificationHelper.notifyIfNewUnread(app)
            InboxWidgetUpdater.update(app, manager.rooms.value)
        } finally {
            if (startedSyncHere) {
                // Senza app in primo piano né servizio sempre connesso, non lasciare la sync accesa.
                withContext(NonCancellable) {
                    manager.pauseSyncIf { !app.isInForeground && !ConfluoSyncService.isRunning }
                }
            }
        }
        return Result.success()
    }

    /** Su API < 31 un lavoro expedited gira come servizio in primo piano e richiede una notifica. */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(
            NotificationHelper.BACKGROUND_CHECK_NOTIFICATION_ID,
            NotificationHelper.buildBackgroundCheckNotification(applicationContext),
        )

    companion object {
        private const val TAG = "ConfluoPushWorker"
        private const val WORK_NAME = "confluo_push_sync"
        private const val WORK_NAME_NOW = "confluo_push_now"
        private const val KEY_FROM_PUSH = "from_push"
        private const val FRESH_ROOMS_TIMEOUT_MS = 20_000L

        /** Controllo immediato, chiamato quando arriva una notifica push. */
        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<PushSyncWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .setInputData(workDataOf(KEY_FROM_PUSH to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME_NOW, ExistingWorkPolicy.REPLACE, req)
        }

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<PushSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                req,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}

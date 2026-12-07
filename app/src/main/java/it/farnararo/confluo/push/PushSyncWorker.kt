package it.farnararo.confluo.push

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.workDataOf
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import it.farnararo.confluo.ConfluoApp
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

class PushSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ConfluoApp ?: return Result.failure()
        val manager = app.matrixManager
        if (!manager.isLoggedIn.value) {
            val restored = manager.tryRestoreSession()
            if (!restored) return Result.success()
            delay(3000)
        } else if (inputData.getBoolean(KEY_FROM_PUSH, false)) {
            // Il push arriva prima che la sync abbia aggiornato la lista stanze.
            delay(2000)
        }

        val unreadRooms = manager.rooms.value.filter {
            !it.isBridgeBotRoom && !it.isLowPriority && (it.unreadCount > 0 || it.isMarkedUnread)
        }
        if (unreadRooms.isNotEmpty()) {
            val top = unreadRooms.first()
            val fingerprint = "${top.id}:${top.lastTimestampMs}:${unreadRooms.size}"
            val lastSeen = app.sessionStore.getLastNotifiedEventId()
            if (lastSeen != fingerprint) {
                val totalUnread = unreadRooms.sumOf { maxOf(it.unreadCount, if (it.isMarkedUnread) 1 else 0) }
                val title = if (unreadRooms.size == 1) {
                    "${top.network.displayName} • ${top.displayName}"
                } else {
                    "$totalUnread nuovi messaggi in ${unreadRooms.size} chat"
                }
                val body = top.lastMessage.ifBlank { "Nuovo messaggio" }
                NotificationHelper.showMessageNotification(
                    context = applicationContext,
                    notificationId = 1001,
                    title = title,
                    body = body,
                )
                app.sessionStore.setLastNotifiedEventId(fingerprint)
            }
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "confluo_push_sync"
        private const val WORK_NAME_NOW = "confluo_push_now"
        private const val KEY_FROM_PUSH = "from_push"

        /** Controllo immediato, chiamato quando arriva una notifica UnifiedPush. */
        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<PushSyncWorker>()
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

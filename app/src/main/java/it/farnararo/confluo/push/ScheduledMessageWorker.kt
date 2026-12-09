package it.farnararo.confluo.push

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import it.farnararo.confluo.ConfluoApp
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

class ScheduledMessageWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ConfluoApp ?: return Result.failure()
        val scheduleId = inputData.getString(KEY_SCHEDULE_ID) ?: return Result.failure()
        val pending = app.sessionStore.loadScheduledMessages()
        val item = pending.firstOrNull { it.id == scheduleId } ?: return Result.success()

        val manager = app.matrixManager
        if (!manager.isLoggedIn.value) {
            val restored = manager.tryRestoreSession()
            if (!restored) return Result.retry()
            delay(2000)
        }

        val sent = manager.sendTextToRoom(item.roomId, item.text, item.replyToEventId)
        if (!sent) return Result.retry()

        val remaining = app.sessionStore.loadScheduledMessages().filterNot { it.id == scheduleId }
        app.sessionStore.saveScheduledMessages(remaining)
        return Result.success()
    }

    companion object {
        private const val KEY_SCHEDULE_ID = "schedule_id"
        private fun uniqueName(id: String) = "confluo_sched_$id"

        fun enqueue(context: Context, scheduleId: String, scheduledAtMs: Long) {
            val delayMs = (scheduledAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
            val req = OneTimeWorkRequestBuilder<ScheduledMessageWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .setInputData(workDataOf(KEY_SCHEDULE_ID to scheduleId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueName(scheduleId),
                ExistingWorkPolicy.REPLACE,
                req,
            )
        }

        fun cancel(context: Context, scheduleId: String) {
            WorkManager.getInstance(context).cancelUniqueWork(uniqueName(scheduleId))
        }
    }
}

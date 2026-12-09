package it.farnararo.confluo.push

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import it.farnararo.confluo.ConfluoApp
import java.util.concurrent.TimeUnit

class ReminderWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ConfluoApp ?: return Result.failure()
        val reminderId = inputData.getString(KEY_REMINDER_ID) ?: return Result.failure()
        val reminders = app.sessionStore.loadReminders()
        val item = reminders.firstOrNull { it.id == reminderId } ?: return Result.success()

        NotificationHelper.showReminderNotification(
            context = app,
            reminderId = item.id,
            roomId = item.roomId,
            roomName = item.roomName,
            previewText = item.previewText,
        )

        val remaining = app.sessionStore.loadReminders().filterNot { it.id == reminderId }
        app.sessionStore.saveReminders(remaining)
        return Result.success()
    }

    companion object {
        private const val KEY_REMINDER_ID = "reminder_id"
        private fun uniqueName(id: String) = "confluo_reminder_$id"

        fun enqueue(context: Context, reminderId: String, remindAtMs: Long) {
            val delayMs = (remindAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
            val req = OneTimeWorkRequestBuilder<ReminderWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(KEY_REMINDER_ID to reminderId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueName(reminderId),
                ExistingWorkPolicy.REPLACE,
                req,
            )
        }

        fun cancel(context: Context, reminderId: String) {
            WorkManager.getInstance(context).cancelUniqueWork(uniqueName(reminderId))
        }
    }
}

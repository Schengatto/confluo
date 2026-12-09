package it.farnararo.confluo.push

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import it.farnararo.confluo.ConfluoApp
import it.farnararo.confluo.MainActivity
import it.farnararo.confluo.model.ChatRoomSummary

object NotificationHelper {
    private const val CHANNEL_ID = "confluo_messages"
    private const val CHANNEL_NAME = "Messaggi"
    private const val STATUS_CHANNEL_ID = "confluo_sync_status"
    private const val STATUS_CHANNEL_NAME = "Connessione in background"
    const val FOREGROUND_NOTIFICATION_ID = 1002
    const val EXTRA_ROOM_ID = "confluo_room_id"

    fun createChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Notifiche nuovi messaggi Confluo"
        }
        val statusChannel = NotificationChannel(
            STATUS_CHANNEL_ID,
            STATUS_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "Stato connessione attiva per notifiche istantanee"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        manager.createNotificationChannel(statusChannel)
    }

    fun buildForegroundSyncNotification(context: Context): Notification {
        createChannel(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            FOREGROUND_NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, STATUS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("Confluo attivo")
            .setContentText("Notifiche istantanee attive")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pendingIntent)
            .build()
    }

    suspend fun notifyIfNewUnread(app: ConfluoApp) {
        val unreadRooms = app.matrixManager.rooms.value.filter {
            !it.isBridgeBotRoom && !it.isLowPriority && (it.unreadCount > 0 || it.isMarkedUnread)
        }
        if (unreadRooms.isEmpty()) return

        val top = latestActiveRoom(unreadRooms)
        val fingerprint = unreadFingerprint(unreadRooms)
        val lastSeen = app.sessionStore.getLastNotifiedEventId()
        if (lastSeen == fingerprint) return

        val totalUnread = unreadRooms.sumOf { maxOf(it.unreadCount, if (it.isMarkedUnread) 1 else 0) }
        val title = if (unreadRooms.size == 1) {
            "${top.network.displayName} • ${top.displayName}"
        } else {
            "$totalUnread nuovi messaggi in ${unreadRooms.size} chat"
        }
        val body = top.lastMessage.ifBlank { "Nuovo messaggio" }
        showMessageNotification(
            context = app,
            notificationId = 1001,
            title = title,
            body = body,
        )
        app.sessionStore.setLastNotifiedEventId(fingerprint)
    }

    private fun latestActiveRoom(rooms: List<ChatRoomSummary>): ChatRoomSummary =
        rooms.maxBy { it.lastTimestampMs }

    private fun unreadFingerprint(rooms: List<ChatRoomSummary>): String =
        rooms
            .sortedBy { it.id }
            .joinToString("|") { "${it.id}:${it.unreadCount}:${it.lastTimestampMs}" }

    fun showMessageNotification(
        context: Context,
        notificationId: Int,
        title: String,
        body: String,
        roomId: String? = null,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!roomId.isNullOrBlank()) {
                putExtra(EXTRA_ROOM_ID, roomId)
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(context).notify(notificationId, notification)
    }

    fun showReminderNotification(
        context: Context,
        reminderId: String,
        roomId: String,
        roomName: String,
        previewText: String,
    ) {
        createChannel(context)
        val notifId = 2000 + (reminderId.hashCode() and 0x0FFF)
        showMessageNotification(
            context = context,
            notificationId = notifId,
            title = "Promemoria: $roomName",
            body = previewText.ifBlank { "Apri la chat per rispondere" },
            roomId = roomId,
        )
    }
}

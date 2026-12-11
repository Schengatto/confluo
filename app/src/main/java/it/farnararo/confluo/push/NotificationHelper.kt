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
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import it.farnararo.confluo.ConfluoApp
import it.farnararo.confluo.MainActivity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object NotificationHelper {
    private const val MESSAGE_NOTIFICATION_ID = 1001
    private const val CHANNEL_ID = "confluo_messages"
    private const val CHANNEL_NAME = "Messaggi"
    private const val STATUS_CHANNEL_ID = "confluo_sync_status"
    private const val STATUS_CHANNEL_NAME = "Connessione in background"
    const val FOREGROUND_NOTIFICATION_ID = 1002
    const val BACKGROUND_CHECK_NOTIFICATION_ID = 1003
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

    /** Notifica (API < 31) mostrata mentre un worker expedited controlla i nuovi messaggi. */
    fun buildBackgroundCheckNotification(context: Context): Notification {
        createChannel(context)
        return NotificationCompat.Builder(context, STATUS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("Confluo")
            .setContentText("Controllo nuovi messaggi")
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    /** Serializza i controlli: servizio sempre connesso e worker push possono arrivare insieme. */
    private val notifyMutex = Mutex()

    /**
     * Notifica solo se almeno una stanza ha attività nuova rispetto all'ultimo stato visto
     * (più non letti o messaggio più recente). Lo stato visto viene sempre aggiornato, così
     * leggere una chat non fa ri-notificare le altre ancora non lette. Se una chat viene letta
     * mentre la notifica è attiva, la cancella o la aggiorna silenziosamente con il conteggio residuo.
     */
    suspend fun notifyIfNewUnread(app: ConfluoApp) = notifyMutex.withLock {
        val rooms = app.matrixManager.rooms.value
        // Lista non ancora caricata: non sovrascrivere lo stato visto con un insieme vuoto.
        if (rooms.isEmpty()) return@withLock
        val unreadRooms = unreadRoomsForNotification(rooms)
        val previous = decodeSeenUnreadState(app.sessionStore.getLastNotifiedEventId())
        val current = unreadStateOf(unreadRooms)
        if (current != previous) {
            app.sessionStore.setLastNotifiedEventId(encodeSeenUnreadState(current))
        }
        val action = resolveUnreadNotificationAction(
            unreadRooms = unreadRooms,
            previous = previous,
            hasActiveNotification = isMessageNotificationActive(app),
        )
        applyNotificationAction(app, action)
    }

    /**
     * Chiamato subito quando l'utente apre o segna come letta una chat: cancella o aggiorna
     * silenziosamente la notifica di sistema senza aspettare il debounce del servizio di sync.
     */
    suspend fun syncNotificationAfterRead(app: ConfluoApp) = notifyMutex.withLock {
        val rooms = app.matrixManager.rooms.value
        if (rooms.isEmpty()) return@withLock
        val unreadRooms = unreadRoomsForNotification(rooms)
        val previous = decodeSeenUnreadState(app.sessionStore.getLastNotifiedEventId())
        val current = unreadStateOf(unreadRooms)
        val pruned = pruneSeenStateAfterRead(previous, current)
        if (pruned != previous) {
            app.sessionStore.setLastNotifiedEventId(encodeSeenUnreadState(pruned))
        }
        if (unreadRooms.isEmpty()) {
            NotificationManagerCompat.from(app).cancel(MESSAGE_NOTIFICATION_ID)
            return@withLock
        }
        if (pruned == previous || !isMessageNotificationActive(app)) return@withLock
        val totalUnread = unreadRooms.sumOf { effectiveUnread(it) }
        applyNotificationAction(
            app = app,
            action = UnreadNotificationAction.Show(
                topRoom = latestActiveRoom(unreadRooms),
                totalUnread = totalUnread,
                unreadRoomCount = unreadRooms.size,
                silent = true,
            ),
        )
    }

    private fun applyNotificationAction(app: ConfluoApp, action: UnreadNotificationAction) {
        when (action) {
            UnreadNotificationAction.NoOp -> Unit
            UnreadNotificationAction.Cancel -> {
                NotificationManagerCompat.from(app).cancel(MESSAGE_NOTIFICATION_ID)
            }
            is UnreadNotificationAction.Show -> {
                val top = action.topRoom
                val title = if (action.unreadRoomCount == 1) {
                    "${top.network.displayName} • ${top.displayName}"
                } else {
                    "${action.totalUnread} nuovi messaggi in ${action.unreadRoomCount} chat"
                }
                val body = top.lastMessage.ifBlank { "Nuovo messaggio" }
                showMessageNotification(
                    context = app,
                    notificationId = MESSAGE_NOTIFICATION_ID,
                    title = title,
                    body = body,
                    // Con una sola chat il tocco apre direttamente quella chat.
                    roomId = top.id.takeIf { action.unreadRoomCount == 1 },
                    extraRoomId = top.id,
                    silent = action.silent,
                    badgeCount = action.totalUnread,
                )
            }
        }
    }

    private fun isMessageNotificationActive(context: Context): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        return runCatching {
            manager.activeNotifications.any { it.id == MESSAGE_NOTIFICATION_ID }
        }.getOrDefault(false)
    }

    /** Rimuove le notifiche dell'account (al logout). */
    fun cancelAccountNotifications(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancelAll() }
    }

    /**
     * @param roomId se presente, il tocco apre questa chat ([EXTRA_ROOM_ID] nell'intent).
     * @param extraRoomId stanza a cui si riferisce la notifica, salvata negli extra della notifica.
     */
    fun showMessageNotification(
        context: Context,
        notificationId: Int,
        title: String,
        body: String,
        roomId: String? = null,
        extraRoomId: String? = roomId,
        silent: Boolean = false,
        badgeCount: Int? = null,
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

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
        if (silent) {
            builder.setSilent(true).setOnlyAlertOnce(true)
        }
        if (badgeCount != null && badgeCount > 0) {
            builder.setNumber(badgeCount)
        }
        if (!extraRoomId.isNullOrBlank()) {
            builder.addExtras(Bundle().apply { putString(EXTRA_ROOM_ID, extraRoomId) })
        }
        val notification = builder.build()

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

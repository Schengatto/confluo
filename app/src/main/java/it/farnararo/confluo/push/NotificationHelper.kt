package it.farnararo.confluo.push

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import it.farnararo.confluo.ConfluoApp
import it.farnararo.confluo.MainActivity
import it.farnararo.confluo.model.ChatRoomSummary
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object NotificationHelper {
    private const val MESSAGE_SUMMARY_NOTIFICATION_ID = 1001
    private const val MESSAGE_GROUP_KEY = "it.farnararo.confluo.MESSAGES"
    private const val ROOM_NOTIFICATION_ID_BASE = 20_000
    private const val CHANNEL_ID = "confluo_messages"
    private const val CHANNEL_NAME = "Messaggi"
    private const val STATUS_CHANNEL_ID = "confluo_sync_status"
    private const val STATUS_CHANNEL_NAME = "Controllo in background"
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
            description = "Stato controllo messaggi in background"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        manager.createNotificationChannel(statusChannel)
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
        val plan = resolvePerRoomNotificationPlan(
            unreadRooms = unreadRooms,
            previous = previous,
            activeRoomIds = activeConversationNotificationRoomIds(app),
            hasActiveSummary = isSummaryNotificationActive(app),
        )
        applyPerRoomNotificationPlan(app, plan)
    }

    /**
     * Chiamato subito quando l'utente apre o segna come letta una chat: cancella solo la notifica
     * di quella conversazione e aggiorna o rimuove silenziosamente il riepilogo di gruppo.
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
        val plan = resolvePerRoomNotificationPlan(
            unreadRooms = unreadRooms,
            previous = previous,
            activeRoomIds = activeConversationNotificationRoomIds(app),
            hasActiveSummary = isSummaryNotificationActive(app),
            forceSilent = true,
        )
        applyPerRoomNotificationPlan(app, plan)
    }

    private suspend fun applyPerRoomNotificationPlan(app: ConfluoApp, plan: PerRoomNotificationPlan) {
        val manager = NotificationManagerCompat.from(app)
        for (roomId in plan.cancelRoomIds) {
            manager.cancel(roomId, ROOM_NOTIFICATION_ID_BASE)
        }
        if (plan.postRooms.isEmpty() && plan.summary == SummaryNotificationAction.NoOp) {
            return
        }
        val appLockEnabled = app.sessionStore.isAppLockEnabled()
        for (update in plan.postRooms) {
            showConversationNotification(
                context = app,
                room = update.room,
                silent = update.silent,
                appLockEnabled = appLockEnabled,
            )
        }
        when (val summary = plan.summary) {
            SummaryNotificationAction.NoOp -> Unit
            SummaryNotificationAction.Cancel -> manager.cancel(MESSAGE_SUMMARY_NOTIFICATION_ID)
            is SummaryNotificationAction.Show -> showGroupSummaryNotification(
                context = app,
                unreadRooms = summary.unreadRooms,
                totalUnread = summary.totalUnread,
                silent = summary.silent,
                appLockEnabled = appLockEnabled,
            )
        }
    }

    private fun showConversationNotification(
        context: Context,
        room: ChatRoomSummary,
        silent: Boolean,
        appLockEnabled: Boolean,
    ) {
        if (!checkNotificationPermission(context)) return

        val unread = effectiveUnread(room)
        val title = "${room.network.displayName} • ${room.displayName}"
        val body = room.lastMessage.ifBlank { "Nuovo messaggio" }
        val content = buildNotificationContent(
            title = title,
            body = body,
            unreadCount = unread,
            appLockEnabled = appLockEnabled,
        )
        val pendingIntent = buildRoomPendingIntent(context, ROOM_NOTIFICATION_ID_BASE, room.id)
        val publicNotification = buildPublicNotification(context, content.publicTitle, content.publicBody)

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(content.visibility)
            .setPublicVersion(publicNotification)
            .setGroup(MESSAGE_GROUP_KEY)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .addExtras(Bundle().apply { putString(EXTRA_ROOM_ID, room.id) })

        if (!appLockEnabled) {
            val me = Person.Builder().setName("Tu").build()
            val sender = Person.Builder().setName(room.displayName).build()
            val style = NotificationCompat.MessagingStyle(me)
                .setConversationTitle(title)
                .setGroupConversation(!room.isDirect)
                .addMessage(
                    body,
                    room.lastTimestampMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    sender,
                )
            builder.setStyle(style)
        }
        if (silent) {
            builder.setSilent(true).setOnlyAlertOnce(true)
        }
        if (unread > 0) {
            builder.setNumber(unread)
        }
        NotificationManagerCompat.from(context).notify(room.id, ROOM_NOTIFICATION_ID_BASE, builder.build())
    }

    private fun showGroupSummaryNotification(
        context: Context,
        unreadRooms: List<ChatRoomSummary>,
        totalUnread: Int,
        silent: Boolean,
        appLockEnabled: Boolean,
    ) {
        if (!checkNotificationPermission(context)) return

        val summaryTitle = if (appLockEnabled) {
            "Confluo"
        } else {
            "$totalUnread nuovi messaggi in ${unreadRooms.size} chat"
        }
        val summaryBody = if (appLockEnabled) {
            "$totalUnread nuovi messaggi"
        } else {
            unreadRooms.take(3).joinToString(", ") { it.displayName }
        }
        val pendingIntent = buildRoomPendingIntent(context, MESSAGE_SUMMARY_NOTIFICATION_ID, roomId = null)
        val publicNotification = buildPublicNotification(context, "Confluo", "$totalUnread nuovi messaggi")

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(summaryTitle)
            .setContentText(summaryBody)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setGroup(MESSAGE_GROUP_KEY)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setNumber(totalUnread)
            .setContentIntent(pendingIntent)

        if (!appLockEnabled) {
            val inboxStyle = NotificationCompat.InboxStyle()
                .setBigContentTitle(summaryTitle)
            unreadRooms.take(5).forEach { room ->
                val preview = room.lastMessage.ifBlank { "Nuovo messaggio" }
                inboxStyle.addLine("${room.displayName}: $preview")
            }
            builder.setStyle(inboxStyle)
        }
        if (silent) {
            builder.setSilent(true).setOnlyAlertOnce(true)
        }
        NotificationManagerCompat.from(context).notify(MESSAGE_SUMMARY_NOTIFICATION_ID, builder.build())
    }

    private fun checkNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun buildRoomPendingIntent(
        context: Context,
        requestCode: Int,
        roomId: String?,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!roomId.isNullOrBlank()) {
                data = Uri.parse("confluo://room/${Uri.encode(roomId)}")
                putExtra(EXTRA_ROOM_ID, roomId)
            }
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildPublicNotification(
        context: Context,
        publicTitle: String,
        publicBody: String,
    ): Notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.sym_action_chat)
        .setContentTitle(publicTitle)
        .setContentText(publicBody)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        .build()

    private fun isSummaryNotificationActive(context: Context): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        return runCatching {
            manager.activeNotifications.any { it.id == MESSAGE_SUMMARY_NOTIFICATION_ID }
        }.getOrDefault(false)
    }

    private fun activeConversationNotificationRoomIds(context: Context): Set<String> {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return emptySet()
        return runCatching {
            manager.activeNotifications
                .filter { it.id == ROOM_NOTIFICATION_ID_BASE }
                .mapNotNull { it.tag?.takeIf(String::isNotBlank) }
                .toSet()
        }.getOrDefault(emptySet())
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
        appLockEnabled: Boolean = false,
        isReminder: Boolean = false,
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
                data = Uri.parse("confluo://room/${Uri.encode(roomId)}")
                putExtra(EXTRA_ROOM_ID, roomId)
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val content = buildNotificationContent(
            title = title,
            body = body,
            unreadCount = badgeCount ?: 1,
            appLockEnabled = appLockEnabled,
            isReminder = isReminder,
        )
        val publicNotification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(content.publicTitle)
            .setContentText(content.publicBody)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(content.visibility)
            .setPublicVersion(publicNotification)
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
        appLockEnabled: Boolean = false,
    ) {
        createChannel(context)
        val notifId = 2000 + (reminderId.hashCode() and 0x0FFF)
        showMessageNotification(
            context = context,
            notificationId = notifId,
            title = "Promemoria: $roomName",
            body = previewText.ifBlank { "Apri la chat per rispondere" },
            roomId = roomId,
            appLockEnabled = appLockEnabled,
            isReminder = true,
        )
    }
}

internal data class NotificationContent(
    val title: String,
    val body: String,
    val publicTitle: String,
    val publicBody: String,
    val visibility: Int,
)

internal fun buildNotificationContent(
    title: String,
    body: String,
    unreadCount: Int,
    appLockEnabled: Boolean,
    isReminder: Boolean = false,
): NotificationContent {
    val genericBody = when {
        isReminder -> "Nuovo promemoria"
        unreadCount > 1 -> "$unreadCount nuovi messaggi"
        else -> "Nuovo messaggio"
    }
    return if (appLockEnabled) {
        NotificationContent(
            title = "Confluo",
            body = genericBody,
            publicTitle = "Confluo",
            publicBody = genericBody,
            visibility = NotificationCompat.VISIBILITY_PRIVATE,
        )
    } else {
        NotificationContent(
            title = title,
            body = body,
            publicTitle = "Confluo",
            publicBody = genericBody,
            visibility = NotificationCompat.VISIBILITY_PRIVATE,
        )
    }
}

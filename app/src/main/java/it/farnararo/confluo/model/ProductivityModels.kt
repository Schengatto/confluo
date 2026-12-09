package it.farnararo.confluo.model

import kotlinx.serialization.Serializable

@Serializable
data class RoomDraft(
    val text: String = "",
    val replyToEventId: String? = null,
    val replyToSender: String? = null,
    val replyToBody: String? = null,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class BookmarkedMessage(
    val roomId: String,
    val roomName: String,
    val eventId: String,
    val senderName: String,
    val body: String,
    val timestampMs: Long,
    val savedAtMs: Long = 0L,
)

@Serializable
data class ScheduledMessage(
    val id: String,
    val roomId: String,
    val roomName: String,
    val text: String,
    val replyToEventId: String? = null,
    val scheduledAtMs: Long,
)

@Serializable
data class ChatReminder(
    val id: String,
    val roomId: String,
    val roomName: String,
    val eventId: String? = null,
    val previewText: String,
    val remindAtMs: Long,
)

enum class AutoArchiveRule(val label: String, val inactivityDays: Int?) {
    OFF("Disattivato", null),
    ON_READ("Alla lettura", 0),
    DAYS_7("Dopo 7 giorni", 7),
    DAYS_30("Dopo 30 giorni", 30),
}

object AutoArchivePolicy {
    private const val DAY_MS = 86_400_000L

    fun roomIdsToAutoArchive(
        rooms: List<ChatRoomSummary>,
        rule: AutoArchiveRule,
        nowMs: Long,
    ): List<String> {
        val days = rule.inactivityDays ?: return emptyList()
        if (days <= 0) return emptyList()
        val cutoffMs = nowMs - days * DAY_MS
        return rooms.filter { room ->
            !room.isPinned &&
                !room.isBridgeBotRoom &&
                !room.isLowPriority &&
                room.unreadCount == 0 &&
                !room.isMarkedUnread &&
                room.lastTimestampMs in 1..cutoffMs
        }.map { it.id }
    }

    fun shouldAutoArchiveOnRead(room: ChatRoomSummary, rule: AutoArchiveRule): Boolean {
        return rule == AutoArchiveRule.ON_READ &&
            !room.isPinned &&
            !room.isBridgeBotRoom &&
            !room.isLowPriority
    }
}

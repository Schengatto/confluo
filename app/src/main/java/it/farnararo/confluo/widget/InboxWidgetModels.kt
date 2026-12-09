package it.farnararo.confluo.widget

import it.farnararo.confluo.model.ChatRoomSummary
import kotlinx.serialization.Serializable

@Serializable
data class WidgetUnreadRoom(
    val id: String,
    val displayName: String,
    val networkLabel: String,
    val lastMessage: String,
    val unreadCount: Int,
    val lastTimestampMs: Long,
)

@Serializable
data class WidgetSnapshot(
    val totalUnread: Int = 0,
    val rooms: List<WidgetUnreadRoom> = emptyList(),
)

object InboxWidgetSnapshotBuilder {
    private const val MAX_ROOMS = 5

    fun build(rooms: List<ChatRoomSummary>): WidgetSnapshot {
        val unreadRooms = rooms
            .filter { !it.isBridgeBotRoom && !it.isLowPriority && (it.unreadCount > 0 || it.isMarkedUnread) }
            .sortedByDescending { it.lastTimestampMs }
        val totalUnread = unreadRooms.sumOf { maxOf(it.unreadCount, if (it.isMarkedUnread) 1 else 0) }
        val items = unreadRooms.take(MAX_ROOMS).map { room ->
            WidgetUnreadRoom(
                id = room.id,
                displayName = room.displayName,
                networkLabel = room.network.shortLabel,
                lastMessage = room.lastMessage.ifBlank { "Nuovo messaggio" },
                unreadCount = maxOf(room.unreadCount, if (room.isMarkedUnread) 1 else 0),
                lastTimestampMs = room.lastTimestampMs,
            )
        }
        return WidgetSnapshot(totalUnread = totalUnread, rooms = items)
    }
}

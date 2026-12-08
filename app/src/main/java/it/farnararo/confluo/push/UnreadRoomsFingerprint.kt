package it.farnararo.confluo.push

import it.farnararo.confluo.model.ChatRoomSummary

internal fun latestActiveRoom(unreadRooms: List<ChatRoomSummary>): ChatRoomSummary =
    unreadRooms.maxBy { it.lastTimestampMs }

internal fun unreadFingerprint(unreadRooms: List<ChatRoomSummary>): String {
    val latest = latestActiveRoom(unreadRooms)
    return "${latest.id}:${latest.lastTimestampMs}:${unreadRooms.size}"
}

package it.farnararo.confluo.data

import it.farnararo.confluo.model.ChatRoomSummary

internal fun findExistingDirectRoomId(
    userId: String,
    rooms: List<ChatRoomSummary>,
    dmRoomIdFor: (String) -> String?,
): String? = runCatching { dmRoomIdFor(userId) }.getOrNull()
    ?: rooms.firstOrNull { summary ->
        summary.isDirect && (
            summary.displayName.equals(userId, ignoreCase = true) ||
                summary.id == userId
            )
    }?.id

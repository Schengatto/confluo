package it.farnararo.confluo.push

import it.farnararo.confluo.model.ChatRoomSummary

/** Stato non letto di una stanza già notificato all'utente. */
internal data class SeenUnreadState(
    val unreadCount: Int,
    val lastTimestampMs: Long,
)

/** Messaggi non letti da mostrare: una chat segnata come non letta conta almeno 1. */
internal fun effectiveUnread(room: ChatRoomSummary): Int =
    maxOf(room.unreadCount, if (room.isMarkedUnread) 1 else 0)

/** Stanze che meritano una notifica: niente bot dei bridge, niente archiviate, solo non lette. */
internal fun unreadRoomsForNotification(rooms: List<ChatRoomSummary>): List<ChatRoomSummary> =
    rooms.filter { !it.isBridgeBotRoom && !it.isLowPriority && effectiveUnread(it) > 0 }

internal fun latestActiveRoom(unreadRooms: List<ChatRoomSummary>): ChatRoomSummary =
    unreadRooms.maxBy { it.lastTimestampMs }

internal fun unreadStateOf(unreadRooms: List<ChatRoomSummary>): Map<String, SeenUnreadState> =
    unreadRooms.associate { it.id to SeenUnreadState(effectiveUnread(it), it.lastTimestampMs) }

/**
 * Stanze con attività nuova rispetto all'ultimo stato notificato: mai viste, con più non letti
 * o con un messaggio più recente. Leggere una chat non rende "nuove" le altre.
 */
internal fun roomsWithNewActivity(
    unreadRooms: List<ChatRoomSummary>,
    previous: Map<String, SeenUnreadState>,
): List<ChatRoomSummary> = unreadRooms.filter { room ->
    val seen = previous[room.id]
    seen == null ||
        room.lastTimestampMs > seen.lastTimestampMs ||
        effectiveUnread(room) > seen.unreadCount
}

/** Una riga per stanza: `roomId<TAB>unread<TAB>timestamp`, ordinate per ID. */
internal fun encodeSeenUnreadState(state: Map<String, SeenUnreadState>): String =
    state.entries
        .sortedBy { it.key }
        .joinToString("\n") { (id, seen) -> "$id\t${seen.unreadCount}\t${seen.lastTimestampMs}" }

/** Righe non valide (es. il vecchio formato a fingerprint unico) vengono ignorate. */
internal fun decodeSeenUnreadState(raw: String?): Map<String, SeenUnreadState> {
    if (raw.isNullOrBlank()) return emptyMap()
    return raw.lineSequence()
        .mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size != 3 || parts[0].isBlank()) return@mapNotNull null
            val unread = parts[1].toIntOrNull() ?: return@mapNotNull null
            val ts = parts[2].toLongOrNull() ?: return@mapNotNull null
            parts[0] to SeenUnreadState(unread, ts)
        }
        .toMap()
}

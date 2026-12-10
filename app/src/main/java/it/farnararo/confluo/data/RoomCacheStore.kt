package it.farnararo.confluo.data

import android.content.Context
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.ChatRoomSummary
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class CachedRoomSummary(
    val id: String,
    val displayName: String,
    val lastMessage: String,
    val lastTimestampMs: Long,
    val unreadCount: Int,
    val isMarkedUnread: Boolean = false,
    val isEncrypted: Boolean,
    val isDirect: Boolean,
    val isPinned: Boolean,
    val isLowPriority: Boolean,
    val network: String,
    val avatarUrl: String? = null,
    val isBridgeBotRoom: Boolean,
    val memberUserIds: List<String> = emptyList(),
    val joinedMembersCount: Int = 2,
    val isWhatsAppStatus: Boolean = false,
) {
    fun toSummary(): ChatRoomSummary {
        val resolvedNetwork = BridgeNetwork.entries.firstOrNull { it.name == network }
            ?: BridgeNetwork.MATRIX
        return ChatRoomSummary(
            id = id,
            displayName = displayName,
            lastMessage = lastMessage,
            lastTimestampMs = lastTimestampMs,
            unreadCount = unreadCount,
            isMarkedUnread = isMarkedUnread,
            isEncrypted = isEncrypted,
            isDirect = isDirect,
            isPinned = isPinned,
            isLowPriority = isLowPriority,
            network = resolvedNetwork,
            avatarUrl = avatarUrl,
            isBridgeBotRoom = isBridgeBotRoom,
            memberUserIds = memberUserIds,
            joinedMembersCount = joinedMembersCount,
            isWhatsAppStatus = isWhatsAppStatus,
        )
    }

    companion object {
        fun fromSummary(summary: ChatRoomSummary): CachedRoomSummary = CachedRoomSummary(
            id = summary.id,
            displayName = summary.displayName,
            lastMessage = summary.lastMessage,
            lastTimestampMs = summary.lastTimestampMs,
            unreadCount = summary.unreadCount,
            isMarkedUnread = summary.isMarkedUnread,
            isEncrypted = summary.isEncrypted,
            isDirect = summary.isDirect,
            isPinned = summary.isPinned,
            isLowPriority = summary.isLowPriority,
            network = summary.network.name,
            avatarUrl = summary.avatarUrl,
            isBridgeBotRoom = summary.isBridgeBotRoom,
            memberUserIds = summary.memberUserIds,
            joinedMembersCount = summary.joinedMembersCount,
            isWhatsAppStatus = summary.isWhatsAppStatus,
        )
    }
}

/**
 * Cache locale su file delle ultime [ChatRoomSummary] sincronizzate,
 * per mostrare subito la lista chat all'avvio senza attendere la sync iniziale.
 */
class RoomCacheStore(private val cacheFile: File) {

    constructor(context: Context) : this(File(context.filesDir, "rooms_cache.json"))

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadRooms(): List<ChatRoomSummary> {
        if (!cacheFile.exists()) return emptyList()
        return runCatching {
            val raw = cacheFile.readText()
            if (raw.isBlank()) return emptyList()
            json.decodeFromString<List<CachedRoomSummary>>(raw).map { it.toSummary() }
        }.getOrElse { emptyList() }
    }

    fun saveRooms(rooms: List<ChatRoomSummary>) {
        runCatching {
            cacheFile.parentFile?.mkdirs()
            val encoded = json.encodeToString(rooms.map(CachedRoomSummary::fromSummary))
            val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmp.writeText(encoded)
            if (!tmp.renameTo(cacheFile)) {
                cacheFile.writeText(encoded)
                tmp.delete()
            }
        }
    }

    fun clear() {
        runCatching { cacheFile.delete() }
    }
}

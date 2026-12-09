package it.farnararo.confluo.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Risolve numeri di telefono (es. chat WhatsApp senza nome profilo) usando la rubrica locale Android.
 */
class ContactNameResolver(
    private val context: Context,
) {
    private val cache = ConcurrentHashMap<String, String>()
    private val misses = ConcurrentHashMap.newKeySet<String>()

    fun clearCache() {
        cache.clear()
        misses.clear()
    }

    fun resolveRoomDisplayName(rawDisplayName: String, memberUserIds: List<String>): String {
        val candidatePhone = extractPhoneCandidate(rawDisplayName, memberUserIds)
        val resolved = if (candidatePhone != null) {
            resolvePhoneOrFallback(candidatePhone, rawDisplayName)
        } else {
            rawDisplayName
        }
        if (resolved == rawDisplayName && candidatePhone != null && isUnresolvedOrMatrixId(rawDisplayName)) {
            if (!isNonPhoneNumericBridgeId(rawDisplayName)) {
                return candidatePhone
            }
        }
        return sanitizeMatrixDisplayName(resolved, isRoom = true)
    }

    fun resolveSenderDisplayName(
        rawSenderName: String,
        senderUserId: String,
        isOwn: Boolean = false,
    ): String {
        val candidatePhone = extractPhoneCandidate(rawSenderName, listOf(senderUserId))
        val resolved = if (candidatePhone != null) {
            resolvePhoneOrFallback(candidatePhone, rawSenderName)
        } else {
            rawSenderName
        }
        if (resolved == rawSenderName && candidatePhone != null && isUnresolvedOrMatrixId(rawSenderName)) {
            if (!isNonPhoneNumericBridgeId(rawSenderName)) {
                return candidatePhone
            }
        }
        return sanitizeMatrixDisplayName(resolved, isRoom = false, isOwn = isOwn)
    }

    private fun resolvePhoneOrFallback(candidatePhone: String, fallback: String): String {
        val cached = cache[candidatePhone]
        if (cached != null) return cached
        if (candidatePhone in misses) return fallback

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return fallback
        }

        val resolved = lookupContactName(candidatePhone)
        if (!resolved.isNullOrBlank()) {
            cache[candidatePhone] = resolved
            return resolved
        }
        misses.add(candidatePhone)
        return fallback
    }

    private fun lookupContactName(phoneNumber: String): String? {
        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phoneNumber),
        )
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    companion object {
        private val PHONE_DISPLAY_REGEX = Regex("""^\+?[\d\s\-().]{7,20}$""")
        private val GHOST_PHONE_REGEX = Regex("""^@?(?:whatsapp|signal|gmessages|telegram)_(\d{7,18})(?::|$)""", RegexOption.IGNORE_CASE)
        private val MATRIX_ID_REGEX = Regex("""^[@!][^:\s]+:[^\s]+$""")
        private val INLINE_MATRIX_ID_REGEX = Regex("""[@!][^:\s]+:[^\s,)]+""")
        private val OPAQUE_BRIDGE_ID_REGEX = Regex("""^(?:lid-\d+|(?:whatsapp|signal|gmessages|telegram|meta|instagram|facebook|messenger|linkedin|discord|slack|subito|vinted|google_messages)_(?:lid-)?\d+)$""", RegexOption.IGNORE_CASE)
        private val PHONE_BRIDGE_PREFIXES = setOf("whatsapp", "signal", "gmessages")
        private val BRIDGE_GHOST_PREFIXES = setOf(
            "whatsapp",
            "signal",
            "gmessages",
            "telegram",
            "meta",
            "instagram",
            "facebook",
            "messenger",
            "linkedin",
            "discord",
            "slack",
            "subito",
            "vinted",
            "google_messages",
        )
        private val FALLBACK_ROOM_NAMES = setOf("empty room", "sconosciuto", "unknown", "~", ".")

        internal fun isMatrixId(value: String): Boolean {
            return MATRIX_ID_REGEX.matches(value.trim())
        }

        private fun isUnresolvedOrMatrixId(value: String): Boolean {
            val trimmed = value.trim()
            return trimmed.isEmpty() ||
                isMatrixId(trimmed) ||
                trimmed.startsWith("!") ||
                trimmed.startsWith("@") ||
                trimmed.lowercase() in FALLBACK_ROOM_NAMES ||
                GHOST_PHONE_REGEX.containsMatchIn(trimmed)
        }

        private fun isNonPhoneNumericBridgeId(value: String): Boolean {
            val localpart = value.trim().removePrefix("@").substringBefore(":")
            val idx = localpart.indexOf('_')
            if (idx <= 0) return false
            val prefix = localpart.substring(0, idx).lowercase()
            val suffix = localpart.substring(idx + 1)
            return prefix in BRIDGE_GHOST_PREFIXES &&
                prefix !in PHONE_BRIDGE_PREFIXES &&
                suffix.isNotEmpty() &&
                suffix.all { it.isDigit() }
        }

        internal fun sanitizeMatrixDisplayName(
            rawName: String,
            isRoom: Boolean,
            isOwn: Boolean = false,
        ): String {
            val trimmed = rawName.trim()
            if (trimmed.isEmpty()) return if (isRoom) "Chat" else if (isOwn) "Tu" else "Utente"
            if (OPAQUE_BRIDGE_ID_REGEX.matches(trimmed)) {
                return if (isOwn) "Tu" else if (isRoom) "Chat" else "Utente"
            }
            if (!isMatrixId(trimmed)) {
                if (INLINE_MATRIX_ID_REGEX.containsMatchIn(trimmed)) {
                    return INLINE_MATRIX_ID_REGEX.replace(trimmed) { match ->
                        sanitizeSingleMatrixId(match.value, isRoom = isRoom, isOwn = isOwn)
                    }
                }
                return rawName
            }
            return sanitizeSingleMatrixId(trimmed, isRoom = isRoom, isOwn = isOwn)
        }

        private fun sanitizeSingleMatrixId(
            trimmed: String,
            isRoom: Boolean,
            isOwn: Boolean,
        ): String {
            if (isOwn) return "Tu"
            if (trimmed.startsWith("!")) return "Chat"

            val localpart = trimmed.removePrefix("@").substringBefore(":")
            val idx = localpart.indexOf('_')
            if (idx > 0) {
                val prefix = localpart.substring(0, idx).lowercase()
                val suffix = localpart.substring(idx + 1)
                if (prefix in BRIDGE_GHOST_PREFIXES && suffix.isNotEmpty()) {
                    if (suffix.startsWith("lid-", ignoreCase = true) && suffix.drop(4).all { it.isDigit() }) {
                        return if (isRoom) "Chat" else "Utente"
                    }
                    if (suffix.all { it.isDigit() }) {
                        if (prefix in PHONE_BRIDGE_PREFIXES && suffix.length >= 7) {
                            return "+$suffix"
                        }
                        return if (isRoom) "Chat" else "Utente"
                    }
                    return suffix
                }
            }
            return localpart.ifBlank { if (isRoom) "Chat" else "Utente" }
        }

        internal fun extractPhoneCandidate(rawDisplayName: String, memberUserIds: List<String>): String? {
            val trimmed = rawDisplayName.trim()
            val cleaned = trimmed.replace(Regex("""\s*\((?:WA|WhatsApp)\)$""", RegexOption.IGNORE_CASE), "").trim()
            if (cleaned.isNotEmpty() && PHONE_DISPLAY_REGEX.matches(cleaned)) {
                val digits = cleaned.filter { it.isDigit() }
                if (digits.length >= 7) {
                    return if (cleaned.startsWith("+")) "+$digits" else digits
                }
            }

            val isUnresolvedName = trimmed.isEmpty() ||
                trimmed.startsWith("!") ||
                trimmed.startsWith("@") ||
                trimmed.lowercase() in FALLBACK_ROOM_NAMES ||
                GHOST_PHONE_REGEX.containsMatchIn(trimmed)

            if (isUnresolvedName) {
                GHOST_PHONE_REGEX.find(trimmed)?.let { match ->
                    val digits = match.groupValues[1]
                    if (digits.length >= 7) return "+$digits"
                }
                for (uid in memberUserIds) {
                    val match = GHOST_PHONE_REGEX.find(uid.trim()) ?: continue
                    val digits = match.groupValues[1]
                    if (digits.length >= 7) return "+$digits"
                }
            }
            return null
        }
    }
}

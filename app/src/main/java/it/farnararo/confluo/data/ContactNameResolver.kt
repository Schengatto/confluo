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
        val candidatePhone = extractPhoneCandidate(rawDisplayName, memberUserIds) ?: return rawDisplayName
        return resolvePhoneOrFallback(candidatePhone, rawDisplayName)
    }

    fun resolveSenderDisplayName(rawSenderName: String, senderUserId: String): String {
        val candidatePhone = extractPhoneCandidate(rawSenderName, listOf(senderUserId)) ?: return rawSenderName
        return resolvePhoneOrFallback(candidatePhone, rawSenderName)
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
        private val FALLBACK_ROOM_NAMES = setOf("empty room", "sconosciuto", "unknown", "~", ".")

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

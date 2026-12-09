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
        val cached = cache[candidatePhone]
        if (cached != null) return cached
        if (candidatePhone in misses) return rawDisplayName

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return rawDisplayName
        }

        val resolved = lookupContactName(candidatePhone)
        if (!resolved.isNullOrBlank()) {
            cache[candidatePhone] = resolved
            return resolved
        }
        misses.add(candidatePhone)
        return rawDisplayName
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
        private val GHOST_PHONE_REGEX = Regex("""^@(?:whatsapp|signal|gmessages|telegram)_(\d{7,18}):""", RegexOption.IGNORE_CASE)

        internal fun extractPhoneCandidate(rawDisplayName: String, memberUserIds: List<String>): String? {
            val trimmed = rawDisplayName.trim()
            if (trimmed.isNotEmpty() && PHONE_DISPLAY_REGEX.matches(trimmed)) {
                val digits = trimmed.filter { it.isDigit() }
                if (digits.length >= 7) {
                    return if (trimmed.startsWith("+")) "+$digits" else digits
                }
            }

            if (trimmed.isEmpty() || trimmed.startsWith("!") || trimmed.startsWith("@")) {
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

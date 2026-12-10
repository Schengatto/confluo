package it.farnararo.confluo.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import it.farnararo.confluo.model.DeviceContact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Risolve numeri di telefono (es. chat WhatsApp senza nome profilo) usando la rubrica locale Android.
 */
class ContactNameResolver(
    private val context: Context,
) {
    private val cache = ConcurrentHashMap<String, String>()
    private val misses = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var cachedContacts: List<DeviceContact>? = null
    @Volatile
    private var cachedCanonicalMap: Map<String, String>? = null

    fun clearCache() {
        cache.clear()
        misses.clear()
        cachedContacts = null
        cachedCanonicalMap = null
    }

    /** Contatti già letti, o null se la rubrica non è ancora stata caricata. Non fa I/O. */
    fun cachedDeviceContacts(): List<DeviceContact>? = cachedContacts

    /** Legge la rubrica sempre su [Dispatchers.IO] (la query al ContentResolver è bloccante). */
    suspend fun loadDeviceContacts(): List<DeviceContact> = withContext(Dispatchers.IO) { getDeviceContacts() }

    /** Bloccante: chiamare solo da thread in background (vedi [loadDeviceContacts]). */
    fun getDeviceContacts(): List<DeviceContact> {
        cachedContacts?.let { return it }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val byId = linkedMapOf<Long, Triple<String, MutableList<String>, MutableList<String>>>()
        val projection = arrayOf(
            ContactsContract.Data.CONTACT_ID,
            ContactsContract.Data.DISPLAY_NAME_PRIMARY,
            ContactsContract.Data.MIMETYPE,
            ContactsContract.Data.DATA1,
        )
        val selection = "${ContactsContract.Data.MIMETYPE} IN (?, ?)"
        val selectionArgs = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE,
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME_PRIMARY)
                val mimeIdx = cursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
                val data1Idx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                while (cursor.moveToNext()) {
                    if (idIdx < 0 || mimeIdx < 0 || data1Idx < 0) continue
                    val contactId = cursor.getLong(idIdx)
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val mime = cursor.getString(mimeIdx).orEmpty()
                    val data1 = cursor.getString(data1Idx).orEmpty().trim()
                    if (data1.isEmpty()) continue
                    val entry = byId.getOrPut(contactId) {
                        Triple(displayName, mutableListOf(), mutableListOf())
                    }
                    when (mime) {
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> entry.second.add(data1)
                        ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE -> entry.third.add(data1)
                    }
                }
            }
        }
        val list = byId.map { (id, triple) ->
            DeviceContact(
                id = id,
                displayName = triple.first,
                phones = triple.second.distinct(),
                nicknames = triple.third.distinct(),
            )
        }
        cachedContacts = list
        return list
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
        val sanitized = stripBridgeSuffix(sanitizeMatrixDisplayName(resolved, isRoom = true))
        val map = cachedCanonicalMap ?: buildCanonicalContactNameMap(getDeviceContacts()).also {
            cachedCanonicalMap = it
        }
        return resolveCanonicalContactName(sanitized, map)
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
        private val OPAQUE_BRIDGE_ID_REGEX = Regex("""^(?:lid-\d+|(?:whatsapp|signal|gmessages|telegram|meta|instagram|facebook|messenger|linkedin|discord|slack|subito|vinted|airbnb|wallapop|google_messages)_(?:lid-)?\d+)$""", RegexOption.IGNORE_CASE)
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
            "airbnb",
            "wallapop",
            "email",
            "google_messages",
        )
        private val FALLBACK_ROOM_NAMES = setOf("empty room", "sconosciuto", "unknown", "~", ".")
        private val BRIDGE_SUFFIX_REGEX = Regex(
            """\s*\((?:WA|WhatsApp|IG|Instagram|TG|Telegram|FB|Messenger|IN|LinkedIn|SMS)\)\s*$""",
            RegexOption.IGNORE_CASE,
        )
        private val DIACRITICS_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")
        private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}]+""")

        internal fun stripBridgeSuffix(name: String): String {
            return name.trim().replace(BRIDGE_SUFFIX_REGEX, "").trim()
        }

        private fun sortedFullNameKey(name: String): String? {
            val clean = stripBridgeSuffix(name)
            if (clean.isEmpty() || PHONE_DISPLAY_REGEX.matches(clean) || isMatrixId(clean)) return null
            val noAccents = java.text.Normalizer.normalize(clean, java.text.Normalizer.Form.NFD)
                .replace(DIACRITICS_REGEX, "")
                .lowercase()
            val tokens = noAccents.split(NON_ALNUM_REGEX).filter { it.length >= 2 }
            if (tokens.size < 2) return null
            return tokens.sorted().joinToString(" ")
        }

        internal fun buildCanonicalContactNameMap(contacts: List<DeviceContact>): Map<String, String> {
            if (contacts.isEmpty()) return emptyMap()
            val buckets = mutableMapOf<String, MutableList<String>>()
            for (c in contacts) {
                val display = c.displayName.trim()
                if (display.isEmpty()) continue
                sortedFullNameKey(display)?.let { key ->
                    buckets.getOrPut(key) { mutableListOf() }.add(display)
                }
            }
            return buckets.mapNotNull { (key, names) ->
                val distinct = names.distinct()
                if (distinct.size == 1) key to distinct.first() else null
            }.toMap()
        }

        internal fun resolveCanonicalContactName(
            sanitizedName: String,
            canonicalMap: Map<String, String>,
        ): String {
            if (canonicalMap.isEmpty()) return sanitizedName
            val key = sortedFullNameKey(sanitizedName) ?: return sanitizedName
            return canonicalMap[key] ?: sanitizedName
        }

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

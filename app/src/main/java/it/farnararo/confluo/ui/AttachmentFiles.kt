package it.farnararo.confluo.ui

import java.io.File

/** Sub-directory of the cache dir where outgoing attachments are staged before upload. */
internal const val OUTGOING_ATTACHMENTS_DIR = "outgoing"

/** Temp files older than this are purged on startup (uploads read them long before). */
internal const val STALE_TEMP_FILE_MS = 24L * 60L * 60L * 1000L

private const val MAX_ATTACHMENT_NAME_LENGTH = 120
private val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")
private val RESERVED_CHARS = Regex("[\\\\/:*?\"<>|]")

/**
 * Turns an untrusted display name (e.g. OpenableColumns.DISPLAY_NAME from another app) into a
 * safe single file name: keeps only the last path segment, removes separators, control chars and
 * "..", and falls back to [fallback] when nothing usable is left.
 */
internal fun sanitizeAttachmentFileName(raw: String?, fallback: String): String {
    val lastSegment = raw.orEmpty()
        .substringAfterLast('/')
        .substringAfterLast('\\')
    var cleaned = lastSegment
        .replace(CONTROL_CHARS, "")
        .replace(RESERVED_CHARS, "_")
    while (cleaned.contains("..")) {
        cleaned = cleaned.replace("..", ".")
    }
    cleaned = cleaned.trim().trim('.').trim()
    if (cleaned.isEmpty()) return fallback
    if (cleaned.length > MAX_ATTACHMENT_NAME_LENGTH) {
        val ext = cleaned.substringAfterLast('.', "").take(10)
        val base = cleaned.substringBeforeLast('.', cleaned)
        cleaned = if (ext.isNotEmpty() && base != cleaned) {
            base.take(MAX_ATTACHMENT_NAME_LENGTH - ext.length - 1) + "." + ext
        } else {
            cleaned.take(MAX_ATTACHMENT_NAME_LENGTH)
        }
    }
    return cleaned
}

/**
 * Removes stale staged attachments, recorded voice notes and played audio temp files from
 * [cacheDir]. Files touched in the last [maxAgeMs] are kept because an upload may still read them.
 */
internal fun purgeStaleChatTempFiles(cacheDir: File, nowMs: Long, maxAgeMs: Long = STALE_TEMP_FILE_MS) {
    val cutoff = nowMs - maxAgeMs
    File(cacheDir, OUTGOING_ATTACHMENTS_DIR).listFiles()?.forEach { entry ->
        if (entry.lastModified() < cutoff) entry.deleteRecursively()
    }
    cacheDir.listFiles()?.forEach { file ->
        val name = file.name
        val isChatTemp = file.isFile && name.endsWith(".m4a") &&
            (name.startsWith("voice_") || name.startsWith("play_"))
        if (isChatTemp && file.lastModified() < cutoff) file.delete()
    }
}

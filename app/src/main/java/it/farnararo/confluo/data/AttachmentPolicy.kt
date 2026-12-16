package it.farnararo.confluo.data

import java.io.File
import java.security.MessageDigest
import java.util.Locale

sealed interface AttachmentDownloadState {
    data object Idle : AttachmentDownloadState
    data object Downloading : AttachmentDownloadState
    data class Downloaded(val file: File) : AttachmentDownloadState
    data class Failed(val message: String) : AttachmentDownloadState
}

object AttachmentPolicy {
    private const val MAX_FILENAME_LENGTH = 120
    private val INVALID_FILENAME_CHARS = Regex("[<>:\"/\\\\|?*\\x00-\\x1F]")

    private val MIME_TO_EXTENSION: Map<String, String> = mapOf(
        "image/jpeg" to "jpg",
        "image/jpg" to "jpg",
        "image/png" to "png",
        "image/gif" to "gif",
        "image/webp" to "webp",
        "image/heic" to "heic",
        "video/mp4" to "mp4",
        "video/webm" to "webm",
        "video/quicktime" to "mov",
        "video/x-matroska" to "mkv",
        "audio/ogg" to "ogg",
        "audio/opus" to "ogg",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "audio/aac" to "m4a",
        "audio/m4a" to "m4a",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "application/pdf" to "pdf",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "text/plain" to "txt",
        "text/csv" to "csv",
        "application/json" to "json",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    )

    private val EXTENSION_TO_MIME: Map<String, String> = mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "heic" to "image/heic",
        "mp4" to "video/mp4",
        "webm" to "video/webm",
        "mov" to "video/quicktime",
        "mkv" to "video/x-matroska",
        "ogg" to "audio/ogg",
        "opus" to "audio/ogg",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "wav" to "audio/wav",
        "pdf" to "application/pdf",
        "zip" to "application/zip",
        "txt" to "text/plain",
        "csv" to "text/csv",
        "json" to "application/json",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    )

    fun resolveExtension(filename: String?, mimeType: String?): String {
        val rawName = filename?.substringAfterLast('/')?.substringAfterLast('\\')
        if (!rawName.isNullOrBlank()) {
            val dot = rawName.lastIndexOf('.')
            if (dot > 0 && dot < rawName.lastIndex) {
                val ext = rawName.substring(dot + 1).lowercase()
                if (ext.length in 1..10 && ext.all { it.isLetterOrDigit() }) {
                    return ext
                }
            }
        }
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return MIME_TO_EXTENSION[normalizedMime] ?: "bin"
    }

    fun resolveMimeType(filename: String?, mimeType: String?): String {
        val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (normalized.isNotBlank() && normalized != "application/octet-stream") {
            return normalized
        }
        val ext = resolveExtension(filename, mimeType)
        return EXTENSION_TO_MIME[ext] ?: "application/octet-stream"
    }

    fun sanitizeFileName(
        rawName: String?,
        mimeType: String?,
        fallbackPrefix: String = "allegato",
    ): String {
        val leaf = rawName
            ?.replace('\\', '/')
            ?.substringAfterLast('/')
            ?.trim()
            .orEmpty()

        val cleaned = leaf
            .replace(INVALID_FILENAME_CHARS, "_")
            .replace(Regex("\\.{2,}"), ".")
            .trim('.', ' ', '_')

        val ext = resolveExtension(cleaned.ifBlank { null }, mimeType)
        val hasSafeExt = cleaned.contains('.') &&
            cleaned.substringAfterLast('.').lowercase() == ext &&
            cleaned.substringBeforeLast('.').isNotBlank()

        val base = when {
            cleaned.isBlank() || cleaned == "." || cleaned == ".." -> fallbackPrefix
            hasSafeExt -> cleaned.substringBeforeLast('.')
            else -> cleaned
        }.take((MAX_FILENAME_LENGTH - ext.length - 1).coerceAtLeast(16)).trim('.', ' ', '_')
            .ifBlank { fallbackPrefix }

        return "$base.$ext"
    }

    fun cacheFileName(cacheKey: String, filename: String?, mimeType: String?): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(cacheKey.toByteArray(Charsets.UTF_8))
        val hex = digest.take(16).joinToString("") { "%02x".format(it) }
        val ext = resolveExtension(filename, mimeType)
        return "$hex.$ext"
    }

    fun formatFileSize(bytes: Long, locale: Locale = Locale.getDefault()): String {
        if (bytes < 0L) return "0 B"
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> "%.1f KB".format(locale, bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> "%.1f MB".format(locale, bytes / (1024.0 * 1024.0))
            else -> "%.2f GB".format(locale, bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }
}

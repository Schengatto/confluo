package it.farnararo.confluo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AttachmentPolicyTest {

    @Test
    fun `sanitizeFileName strips path traversal and invalid characters`() {
        val sanitized = AttachmentPolicy.sanitizeFileName(
            rawName = "../../etc/passwd?bad*name.pdf",
            mimeType = "application/pdf",
        )
        assertFalse(sanitized.contains("/"))
        assertFalse(sanitized.contains("\\"))
        assertFalse(sanitized.contains(".."))
        assertFalse(sanitized.contains("?"))
        assertFalse(sanitized.contains("*"))
        assertTrue(sanitized.endsWith(".pdf"))
    }

    @Test
    fun `sanitizeFileName handles Windows backslash paths`() {
        val sanitized = AttachmentPolicy.sanitizeFileName(
            rawName = "..\\..\\secret\\report.docx",
            mimeType = null,
        )
        assertEquals("report.docx", sanitized)
    }

    @Test
    fun `sanitizeFileName falls back when name is blank or dots`() {
        assertEquals(
            "allegato.png",
            AttachmentPolicy.sanitizeFileName("   ", "image/png"),
        )
        assertEquals(
            "allegato.pdf",
            AttachmentPolicy.sanitizeFileName("...", "application/pdf"),
        )
    }

    @Test
    fun `sanitizeFileName appends extension derived from mime when missing`() {
        assertEquals(
            "fattura.pdf",
            AttachmentPolicy.sanitizeFileName("fattura", "application/pdf"),
        )
    }

    @Test
    fun `sanitizeFileName truncates very long filenames preserving extension`() {
        val longName = "a".repeat(250) + ".mp4"
        val sanitized = AttachmentPolicy.sanitizeFileName(longName, "video/mp4")
        assertTrue(sanitized.length <= 120)
        assertTrue(sanitized.endsWith(".mp4"))
    }

    @Test
    fun `resolveMimeType prefers explicit non generic mime and falls back to extension`() {
        assertEquals("image/webp", AttachmentPolicy.resolveMimeType("photo.bin", "image/webp"))
        assertEquals("application/pdf", AttachmentPolicy.resolveMimeType("doc.pdf", "application/octet-stream"))
        assertEquals("video/mp4", AttachmentPolicy.resolveMimeType("clip.mp4", null))
        assertEquals("application/octet-stream", AttachmentPolicy.resolveMimeType("unknown", null))
    }

    @Test
    fun `cacheFileName is deterministic and safe`() {
        val first = AttachmentPolicy.cacheFileName("mxc://server/abc/def", "../report.pdf", "application/pdf")
        val second = AttachmentPolicy.cacheFileName("mxc://server/abc/def", "../report.pdf", "application/pdf")
        assertEquals(first, second)
        assertTrue(first.endsWith(".pdf"))
        assertFalse(first.contains("/"))
        assertFalse(first.contains(".."))
    }

    @Test
    fun `formatFileSize formats bytes kilobytes and megabytes`() {
        assertEquals("512 B", AttachmentPolicy.formatFileSize(512, Locale.US))
        assertEquals("2.0 KB", AttachmentPolicy.formatFileSize(2048, Locale.US))
        assertEquals(
            "3.5 MB",
            AttachmentPolicy.formatFileSize((3.5 * 1024 * 1024).toLong(), Locale.US),
        )
    }

    @Test
    fun `formatFileSize uses the decimal separator of the given locale`() {
        assertEquals("2,0 KB", AttachmentPolicy.formatFileSize(2048, Locale.ITALY))
        assertEquals(
            "3,5 MB",
            AttachmentPolicy.formatFileSize((3.5 * 1024 * 1024).toLong(), Locale.ITALY),
        )
        assertEquals(
            "1,50 GB",
            AttachmentPolicy.formatFileSize((1.5 * 1024 * 1024 * 1024).toLong(), Locale.ITALY),
        )
    }

    @Test
    fun `formatFileSize does not depend on the JVM default locale`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ITALY)
            assertEquals("2.0 KB", AttachmentPolicy.formatFileSize(2048, Locale.US))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}

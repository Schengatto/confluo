package it.farnararo.confluo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomPreviewResolutionTest {

    @Test
    fun `live message preview wins over cached preview`() {
        val resolved = resolveRoomPreview(
            livePreview = RoomMessagePreview(
                text = "Ci vediamo alle 18",
                timestampMs = 2_000L,
                senderId = "@francesco:example.com",
                isOwn = false,
            ),
            serviceEventTimestampMs = 2_000L,
            cachedPreview = RoomMessagePreview(
                text = "Messaggio vecchio",
                timestampMs = 1_000L,
                senderId = "@me:example.com",
                isOwn = true,
            ),
            currentUserId = "@me:example.com",
            ownGhostIds = emptySet(),
        )

        assertEquals("Ci vediamo alle 18", resolved.text)
        assertEquals(2_000L, resolved.timestampMs)
        assertFalse(resolved.isFromMe)
        assertFalse(resolved.needsTimelineFallback)
    }

    @Test
    fun `service event preserves cached real message and timestamp`() {
        val resolved = resolveRoomPreview(
            livePreview = null,
            serviceEventTimestampMs = 5_000L,
            cachedPreview = RoomMessagePreview(
                text = "Ti ho scritto poco fa",
                timestampMs = 4_000L,
                senderId = "@whatsapp_me:example.com",
                isOwn = false,
            ),
            currentUserId = "@me:example.com",
            ownGhostIds = setOf("@whatsapp_me:example.com"),
        )

        assertEquals("Ti ho scritto poco fa", resolved.text)
        assertEquals(4_000L, resolved.timestampMs)
        assertTrue(resolved.isFromMe)
        assertFalse(resolved.needsTimelineFallback)
    }

    @Test
    fun `service event without cache returns blank text and triggers timeline fallback`() {
        val resolved = resolveRoomPreview(
            livePreview = null,
            serviceEventTimestampMs = 5_000L,
            cachedPreview = null,
            currentUserId = "@me:example.com",
            ownGhostIds = emptySet(),
        )

        assertEquals("", resolved.text)
        assertEquals(5_000L, resolved.timestampMs)
        assertFalse(resolved.isFromMe)
        assertTrue(resolved.needsTimelineFallback)
    }

    @Test
    fun `no event and no cache does not trigger timeline fallback`() {
        val resolved = resolveRoomPreview(
            livePreview = null,
            serviceEventTimestampMs = 0L,
            cachedPreview = null,
            currentUserId = "@me:example.com",
            ownGhostIds = emptySet(),
        )

        assertEquals("", resolved.text)
        assertEquals(0L, resolved.timestampMs)
        assertFalse(resolved.isFromMe)
        assertFalse(resolved.needsTimelineFallback)
    }

    @Test
    fun `local pending send marks preview as from me`() {
        val resolved = resolveRoomPreview(
            livePreview = RoomMessagePreview(
                text = "Invio in corso...",
                timestampMs = 9_000L,
                isOwn = true,
                isLocalPending = true,
            ),
            serviceEventTimestampMs = 9_000L,
            cachedPreview = null,
            currentUserId = "@me:example.com",
            ownGhostIds = emptySet(),
        )

        assertEquals("Invio in corso...", resolved.text)
        assertEquals(9_000L, resolved.timestampMs)
        assertTrue(resolved.isFromMe)
        assertFalse(resolved.needsTimelineFallback)
    }

    @Test
    fun `legacy service preview texts are recognized`() {
        assertTrue(isLegacyServicePreviewText("Cambio membri"))
        assertTrue(isLegacyServicePreviewText("  Profilo aggiornato  "))
        assertFalse(isLegacyServicePreviewText("Ciao, cambio membri domani"))
        assertFalse(isLegacyServicePreviewText(""))
    }
}

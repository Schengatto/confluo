package it.farnararo.confluo

import it.farnararo.confluo.data.ContactNameResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactNameResolverTest {

    @Test
    fun extractsPhoneFromFormattedDisplayName() {
        assertEquals(
            "+393331234567",
            ContactNameResolver.extractPhoneCandidate("+39 333 123 4567", emptyList()),
        )
        assertEquals(
            "3331234567",
            ContactNameResolver.extractPhoneCandidate("333-123-4567", emptyList()),
        )
    }

    @Test
    fun extractsPhoneFromWhatsAppGhostUserIdWhenDisplayNameIsRoomId() {
        assertEquals(
            "+393339283949",
            ContactNameResolver.extractPhoneCandidate(
                "!abc123:example.org",
                listOf("@alice:example.org", "@whatsapp_393339283949:example.org"),
            ),
        )
    }

    @Test
    fun ignoresRegularContactOrGroupNames() {
        assertNull(
            ContactNameResolver.extractPhoneCandidate(
                "Mario Rossi",
                listOf("@whatsapp_393339283949:example.org"),
            ),
        )
    }

    @Test
    fun extractsPhoneForFallbackRoomNamesAndWaSuffix() {
        assertEquals(
            "+393339283949",
            ContactNameResolver.extractPhoneCandidate(
                "Empty Room",
                listOf("@whatsapp_393339283949:example.org"),
            ),
        )
        assertEquals(
            "+393339283949",
            ContactNameResolver.extractPhoneCandidate(
                "~",
                listOf("@whatsapp_393339283949:example.org"),
            ),
        )
        assertEquals(
            "+393331234567",
            ContactNameResolver.extractPhoneCandidate("+39 333 123 4567 (WA)", emptyList()),
        )
        assertEquals(
            "+393339283949",
            ContactNameResolver.extractPhoneCandidate("whatsapp_393339283949", emptyList()),
        )
    }
}

package it.farnararo.confluo

import it.farnararo.confluo.data.ContactNameResolver
import it.farnararo.confluo.data.effectiveUnreadCount
import it.farnararo.confluo.data.findOwnBridgeGhostIds
import it.farnararo.confluo.data.isOwnCustomBridgeGhost
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.model.DeviceContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun hidesMatrixRoomAndUserIdsInChatNames() {
        assertTrue(ContactNameResolver.isMatrixId("@alice:example.org"))
        assertTrue(ContactNameResolver.isMatrixId("!abc123:example.org"))
        assertFalse(ContactNameResolver.isMatrixId("Mario Rossi"))

        assertEquals(
            "Chat",
            ContactNameResolver.sanitizeMatrixDisplayName("!abc123:example.org", isRoom = true),
        )
        assertEquals(
            "+393339283949",
            ContactNameResolver.sanitizeMatrixDisplayName("@whatsapp_393339283949:example.org", isRoom = true),
        )
        assertEquals(
            "Chat",
            ContactNameResolver.sanitizeMatrixDisplayName("@telegram_123456789:example.org", isRoom = true),
        )
        assertEquals(
            "Utente",
            ContactNameResolver.sanitizeMatrixDisplayName("@subito_987654:example.org", isRoom = false),
        )
        assertEquals(
            "Utente",
            ContactNameResolver.sanitizeMatrixDisplayName("@airbnb_987654:example.org", isRoom = false),
        )
        assertEquals(
            "mario.rossi",
            ContactNameResolver.sanitizeMatrixDisplayName("@instagram_mario.rossi:example.org", isRoom = false),
        )
        assertEquals(
            "alice",
            ContactNameResolver.sanitizeMatrixDisplayName("@alice:example.org", isRoom = false),
        )
        assertEquals(
            "Tu",
            ContactNameResolver.sanitizeMatrixDisplayName("@lorenzo:example.org", isRoom = false, isOwn = true),
        )
        assertEquals(
            "Mario Rossi",
            ContactNameResolver.sanitizeMatrixDisplayName("Mario Rossi", isRoom = true),
        )
        assertEquals(
            "Utente",
            ContactNameResolver.sanitizeMatrixDisplayName("lid-55602730500349", isRoom = false),
        )
        assertEquals(
            "Tu",
            ContactNameResolver.sanitizeMatrixDisplayName("lid-108293355778217", isRoom = false, isOwn = true),
        )
        assertEquals(
            "Utente",
            ContactNameResolver.sanitizeMatrixDisplayName("@whatsapp_lid-55602730500349:matrix.farnararo.it", isRoom = false),
        )
        assertEquals(
            "alice, bob",
            ContactNameResolver.sanitizeMatrixDisplayName("@alice:example.org, @bob:example.org", isRoom = true),
        )
    }

    @Test
    fun hidesEmailGhostIdsInChatNames() {
        assertEquals(
            "Utente",
            ContactNameResolver.sanitizeMatrixDisplayName("@email_12345:example.org", isRoom = false),
        )
        assertEquals(
            "mario.rossi_gmail.com",
            ContactNameResolver.sanitizeMatrixDisplayName("@email_mario.rossi_gmail.com:example.org", isRoom = false),
        )
    }

    @Test
    fun keepsEmailSubjectsAsRoomNames() {
        assertEquals(
            "(senza oggetto)",
            ContactNameResolver.sanitizeMatrixDisplayName("(senza oggetto)", isRoom = true),
        )
        assertEquals(
            "Fattura 2024-03-15",
            ContactNameResolver.sanitizeMatrixDisplayName("Fattura 2024-03-15", isRoom = true),
        )
    }

    @Test
    fun detectsOwnBridgeGhostAcrossDmRooms() {
        val own = "@whatsapp_lid-108293355778217:matrix.farnararo.it"
        val barbara = "@whatsapp_lid-55602730500349:matrix.farnararo.it"
        val marco = "@whatsapp_393331234567:matrix.farnararo.it"

        val detected = findOwnBridgeGhostIds(
            mapOf(
                BridgeNetwork.WHATSAPP to listOf(
                    setOf(own, barbara),
                    setOf(own, marco),
                ),
            ),
        )
        assertEquals(setOf(own), detected)
    }

    @Test
    fun doesNotTreatRepeatedPeerInDuplicateRoomsAsOwnGhost() {
        val own = "@vinted_3223688880:matrix.farnararo.it"
        val peer = "@vinted_182946971:matrix.farnararo.it"
        val otherPeer = "@vinted_3209264288:matrix.farnararo.it"

        // Duplicate rooms with the exact same pair must not mark the peer as own.
        assertEquals(
            emptySet<String>(),
            findOwnBridgeGhostIds(
                mapOf(
                    BridgeNetwork.VINTED to listOf(
                        setOf(own, peer),
                        setOf(own, peer),
                    ),
                ),
            ),
        )

        // When a second distinct peer exists with our own ghost, only our own ghost is detected.
        assertEquals(
            setOf(own),
            findOwnBridgeGhostIds(
                mapOf(
                    BridgeNetwork.VINTED to listOf(
                        setOf(own, peer),
                        setOf(own, peer),
                        setOf(own, otherPeer),
                    ),
                ),
            ),
        )

        // A duplicate room where only the peer spoke is a strict subset and must not mark the peer as own.
        assertEquals(
            emptySet<String>(),
            findOwnBridgeGhostIds(
                mapOf(
                    BridgeNetwork.VINTED to listOf(
                        setOf(peer),
                        setOf(own, peer),
                    ),
                ),
            ),
        )
    }

    @Test
    fun detectsMultipleOwnBridgeGhostsForSameNetwork() {
        val ownPhone = "@whatsapp_393330000000:matrix.farnararo.it"
        val ownLid = "@whatsapp_lid-108293355778217:matrix.farnararo.it"

        val detected = findOwnBridgeGhostIds(
            mapOf(
                BridgeNetwork.WHATSAPP to listOf(
                    setOf(ownPhone, "@whatsapp_barbara:matrix.farnararo.it"),
                    setOf(ownPhone, "@whatsapp_pietro:matrix.farnararo.it"),
                    setOf(ownLid, "@whatsapp_carlo:matrix.farnararo.it"),
                    setOf(ownLid, "@whatsapp_davide:matrix.farnararo.it"),
                ),
            ),
        )
        assertEquals(setOf(ownPhone, ownLid), detected)
    }

    @Test
    fun recognizesOwnCustomBridgeGhostFromTuDisplayName() {
        assertTrue(isOwnCustomBridgeGhost("@vinted_3223688880:matrix.farnararo.it", "Tu", "matrix.farnararo.it"))
        assertTrue(isOwnCustomBridgeGhost("@airbnb_777:matrix.farnararo.it", "Tu", "matrix.farnararo.it"))
        assertTrue(isOwnCustomBridgeGhost("@wallapop_me_hash_999:matrix.farnararo.it", "Tu", "matrix.farnararo.it"))
        assertFalse(isOwnCustomBridgeGhost("@vinted_182946971:matrix.farnararo.it", "ctorresl", "matrix.farnararo.it"))
        assertFalse(isOwnCustomBridgeGhost("@airbnb_888:matrix.farnararo.it", "Elena Rossi", "matrix.farnararo.it"))
        assertFalse(isOwnCustomBridgeGhost("@wallapop_peer_555:matrix.farnararo.it", "Marco", "matrix.farnararo.it"))
        assertFalse(isOwnCustomBridgeGhost("@whatsapp_123:matrix.farnararo.it", "Tu", "matrix.farnararo.it"))
    }

    @Test
    fun ownLatestMessageSuppressesUnreadCount() {
        assertEquals(0, effectiveUnreadCount(rawUnreadCount = 3, isLatestFromMe = true))
        assertEquals(0, effectiveUnreadCount(rawUnreadCount = 0, isLatestFromMe = true))
        assertEquals(3, effectiveUnreadCount(rawUnreadCount = 3, isLatestFromMe = false))
    }

    @Test
    fun stripsBridgeSuffixAndResolvesCanonicalContactName() {
        assertEquals("Roberto Del Perugia", ContactNameResolver.stripBridgeSuffix("Roberto Del Perugia (WA)"))
        assertEquals("Enrico Schintu", ContactNameResolver.stripBridgeSuffix("Enrico Schintu (LinkedIn)"))

        val contacts = listOf(
            DeviceContact(id = 1L, displayName = "Nicolò Rossi"),
            DeviceContact(id = 2L, displayName = "Francesco Galvani"),
        )
        val map = ContactNameResolver.buildCanonicalContactNameMap(contacts)
        assertEquals("Nicolò Rossi", ContactNameResolver.resolveCanonicalContactName("Rossi Nicolo", map))
        assertEquals("Francesco Galvani", ContactNameResolver.resolveCanonicalContactName("francesco galvani", map))
        assertEquals("Simone Agus", ContactNameResolver.resolveCanonicalContactName("Simone Agus", map))
    }
}

import XCTest
@testable import ConfluoCore

/// Lightweight mock Matrix session for deterministic `ConfluoStore` tests.
private actor MockMatrixSession: MatrixSessionProtocol {
    var storedCredentials: SessionCredentials?
    var sentMessages: [(roomId: String, body: String)] = []
    var taggedRooms: [(roomId: String, tag: String, added: Bool)] = []

    var credentials: SessionCredentials? { storedCredentials }

    func restore(credentials: SessionCredentials) async {
        storedCredentials = credentials
    }

    func login(homeserver: String, username: String, password: String) async throws -> SessionCredentials {
        let creds = SessionCredentials(
            homeserverURL: "https://matrix.example.org",
            userId: "@\(username):example.org",
            accessToken: "mock-token",
            deviceId: "DEV1"
        )
        storedCredentials = creds
        return creds
    }

    func logout() async throws {
        storedCredentials = nil
    }

    func sync(since: String?, timeoutMs: Int) async throws -> SyncBatch {
        SyncBatch(nextBatch: "batch-1")
    }

    func loadMessages(roomId: String, from: String?, limit: Int) async throws -> TimelinePage {
        TimelinePage(messages: [], prevBatch: nil)
    }

    func sendText(
        roomId: String,
        body: String,
        replyToEventId: String?,
        replyToSender: String?,
        replyToBody: String?
    ) async throws -> String {
        sentMessages.append((roomId, body))
        return "$sent-\(sentMessages.count)"
    }

    func editMessage(roomId: String, targetEventId: String, newBody: String) async throws -> String {
        "$edit-1"
    }

    func redactEvent(roomId: String, eventId: String, reason: String?) async throws {}

    func sendReaction(roomId: String, targetEventId: String, emoji: String) async throws -> String {
        "$react-1"
    }

    func uploadMedia(data: Data, mimeType: String, filename: String) async throws -> String {
        "mxc://example.org/media1"
    }

    func sendMedia(
        roomId: String,
        mxcUrl: String,
        filename: String,
        mimeType: String,
        kind: MessageKind,
        size: Int
    ) async throws -> String {
        "$media-1"
    }

    func downloadMedia(mxcUrl: String) async throws -> Data {
        Data()
    }

    func markRead(roomId: String, eventId: String) async throws {}
    func sendTyping(roomId: String, isTyping: Bool, timeoutMs: Int) async throws {}

    func setRoomTag(roomId: String, tag: String, order: Double?) async throws {
        taggedRooms.append((roomId, tag, true))
    }

    func removeRoomTag(roomId: String, tag: String) async throws {
        taggedRooms.append((roomId, tag, false))
    }

    func searchUsers(query: String, limit: Int) async throws -> [UserSearchHit] {
        [UserSearchHit(userId: "@bob:example.org", displayName: "Bob")]
    }

    func createDirectRoom(with userId: String) async throws -> String {
        "!dm-\(userId)"
    }

    func joinRoom(roomIdOrAlias: String) async throws -> String {
        roomIdOrAlias
    }

    func mxcThumbnailURL(mxcUrl: String?, width: Int, height: Int) async -> URL? {
        nil
    }
}

@MainActor
final class ConfluoStoreTests: XCTestCase {
    func testRoomFilteringSortingAndTabs() {
        let store = ConfluoStore(
            client: MockMatrixSession(),
            credentialStore: InMemoryCredentialStore()
        )

        store.rooms = [
            ChatRoomSummary(
                id: "!wa:ex",
                displayName: "Luca",
                lastMessage: "A domani",
                lastTimestampMs: 1_000,
                unreadCount: 2,
                isEncrypted: true,
                isDirect: true,
                isPinned: false,
                isLowPriority: false,
                network: .whatsapp,
                isBridgeBotRoom: false
            ),
            ChatRoomSummary(
                id: "!tg-pinned:ex",
                displayName: "Elena",
                lastMessage: "Perfetto",
                lastTimestampMs: 500,
                unreadCount: 0,
                isEncrypted: true,
                isDirect: true,
                isPinned: true,
                isLowPriority: false,
                network: .telegram,
                isBridgeBotRoom: false
            ),
            ChatRoomSummary(
                id: "!archived:ex",
                displayName: "Vecchia chat",
                lastMessage: "Archiviata",
                lastTimestampMs: 2_000,
                unreadCount: 5,
                isEncrypted: false,
                isDirect: true,
                isPinned: false,
                isLowPriority: true,
                network: .instagram,
                isBridgeBotRoom: false
            ),
            ChatRoomSummary(
                id: "!bot:ex",
                displayName: "WhatsApp Bridge Bot",
                lastMessage: "Logged in",
                lastTimestampMs: 3_000,
                unreadCount: 0,
                isEncrypted: false,
                isDirect: true,
                isPinned: false,
                isLowPriority: false,
                network: .whatsapp,
                isBridgeBotRoom: true
            ),
        ]

        // Default Inbox: pinned first, excludes archived and bridge bot rooms.
        store.selectedTab = .inbox
        XCTAssertEqual(store.filteredRooms.map(\.id), ["!tg-pinned:ex", "!wa:ex"])
        XCTAssertEqual(store.totalUnreadCount, 2)

        // Unread tab: only unread non-archived conversations.
        store.selectedTab = .unread
        XCTAssertEqual(store.filteredRooms.map(\.id), ["!wa:ex"])

        // Archive tab: only low-priority conversations.
        store.selectedTab = .archive
        XCTAssertEqual(store.filteredRooms.map(\.id), ["!archived:ex"])

        // Network filter + search query.
        store.selectedTab = .inbox
        store.selectedNetwork = .whatsapp
        XCTAssertEqual(store.filteredRooms.map(\.id), ["!wa:ex"])

        store.selectedNetwork = nil
        store.searchQuery = "elena"
        XCTAssertEqual(store.filteredRooms.map(\.id), ["!tg-pinned:ex"])
    }

    func testApplySyncBatchUpdatesMessagesAndReactions() {
        let store = ConfluoStore(
            client: MockMatrixSession(),
            credentialStore: InMemoryCredentialStore()
        )
        store.credentials = SessionCredentials(
            homeserverURL: "https://matrix.example.org",
            userId: "@me:example.org",
            accessToken: "tok",
            deviceId: "D1"
        )

        let msg = ChatMessage(
            id: "$m1",
            eventId: "$m1",
            senderId: "@whatsapp_123:example.org",
            senderName: "Marco",
            isOwn: false,
            timestampMs: 10_000,
            body: "Ciao!",
            kind: .text,
            roomId: "!r1:example.org"
        )
        let batch = SyncBatch(
            nextBatch: "s2",
            joinedRooms: [
                SyncedRoomUpdate(
                    roomId: "!r1:example.org",
                    name: "Marco",
                    isEncrypted: true,
                    unreadCount: 1,
                    joinedMemberCount: 2,
                    memberUserIds: ["@me:example.org", "@whatsapp_123:example.org"],
                    timelineMessages: [msg],
                    reactionEvents: [
                        ReactionEventUpdate(
                            eventId: "$rx1",
                            targetEventId: "$m1",
                            senderId: "@me:example.org",
                            emoji: "🔥"
                        ),
                    ]
                ),
            ],
            directRoomIds: ["!r1:example.org"]
        )

        store.applySyncBatch(batch, isInitialSync: true)

        XCTAssertEqual(store.rooms.count, 1)
        XCTAssertEqual(store.rooms.first?.network, .whatsapp)
        XCTAssertEqual(store.messagesByRoom["!r1:example.org"]?.count, 1)
        XCTAssertEqual(store.messagesByRoom["!r1:example.org"]?.first?.reactions.first?.emoji, "🔥")
        XCTAssertEqual(store.messagesByRoom["!r1:example.org"]?.first?.reactions.first?.reactedByMe, true)
    }

    func testSendMessageAndTogglePin() async {
        let mock = MockMatrixSession()
        let store = ConfluoStore(client: mock, credentialStore: InMemoryCredentialStore())
        store.credentials = SessionCredentials(
            homeserverURL: "https://matrix.example.org",
            userId: "@me:example.org",
            accessToken: "tok",
            deviceId: "D1"
        )
        store.rooms = [
            ChatRoomSummary(
                id: "!r1:ex",
                displayName: "Test",
                lastMessage: "",
                lastTimestampMs: 100,
                unreadCount: 0,
                isEncrypted: false,
                isDirect: true,
                isPinned: false,
                isLowPriority: false,
                network: .matrix,
                isBridgeBotRoom: false
            ),
        ]

        await store.sendMessage("Ciao mondo", in: "!r1:ex")
        XCTAssertEqual(store.messagesByRoom["!r1:ex"]?.last?.body, "Ciao mondo")
        XCTAssertEqual(store.messagesByRoom["!r1:ex"]?.last?.sendStatus, .sent)

        await store.togglePin(roomId: "!r1:ex")
        XCTAssertEqual(store.rooms.first?.isPinned, true)
    }
}

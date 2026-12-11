import XCTest
@testable import ConfluoCore

final class BridgeNetworkDetectorTests: XCTestCase {
    func testAllTwentyNineNetworksArePresent() {
        XCTAssertEqual(BridgeNetwork.allCases.count, 29)
        XCTAssertEqual(BridgeNetwork.filterableNetworks.count, 29)
    }

    func testDetectNetworkFromGhostUserIds() {
        XCTAssertEqual(
            BridgeNetworkDetector.detectNetwork(
                displayName: "Marco",
                topic: nil,
                canonicalAlias: nil,
                memberUserIds: ["@alice:example.org", "@whatsapp_393331234567:example.org"]
            ),
            .whatsapp
        )
        XCTAssertEqual(
            BridgeNetworkDetector.detectNetwork(
                displayName: "Design Team",
                topic: nil,
                canonicalAlias: nil,
                memberUserIds: ["@alice:example.org", "@slack_U12345:example.org"]
            ),
            .slack
        )
        XCTAssertEqual(
            BridgeNetworkDetector.detectNetwork(
                displayName: "Venditore",
                topic: nil,
                canonicalAlias: nil,
                memberUserIds: ["@alice:example.org", "@vinted_9876:example.org"]
            ),
            .vinted
        )
        XCTAssertEqual(
            BridgeNetworkDetector.detectNetwork(
                displayName: "Regular Chat",
                topic: nil,
                canonicalAlias: nil,
                memberUserIds: ["@alice:example.org", "@bob:example.org"]
            ),
            .matrix
        )
    }

    func testDetectNetworkFromExactDisplayName() {
        XCTAssertEqual(
            BridgeNetworkDetector.detectNetwork(
                displayName: "X",
                topic: nil,
                canonicalAlias: nil,
                memberUserIds: []
            ),
            .x
        )
        XCTAssertEqual(
            BridgeNetworkDetector.detectNetwork(
                displayName: "Subito.it",
                topic: nil,
                canonicalAlias: nil,
                memberUserIds: []
            ),
            .subito
        )
    }

    func testWhatsAppStatusRoomDetection() {
        XCTAssertTrue(
            BridgeNetworkDetector.isWhatsAppStatusRoom(
                rawName: "WhatsApp Status Broadcast",
                topic: nil
            )
        )
        XCTAssertTrue(
            BridgeNetworkDetector.isWhatsAppStatusRoom(
                rawName: "Stories",
                topic: "WhatsApp status updates from your contacts"
            )
        )
        XCTAssertTrue(
            BridgeNetworkDetector.isWhatsAppStatusRoom(
                rawName: nil,
                topic: nil,
                canonicalAlias: "#status@broadcast:example.org"
            )
        )
        XCTAssertFalse(
            BridgeNetworkDetector.isWhatsAppStatusRoom(
                rawName: "Family Group",
                topic: "Weekend plans"
            )
        )
    }

    func testBridgeBotRoomDetection() {
        XCTAssertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName: "WhatsApp Bridge Bot",
                memberUserIds: ["@alice:example.org", "@whatsappbot:example.org"],
                isDirect: true,
                joinedMembersCount: 2
            )
        )
        XCTAssertTrue(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName: "Telegram",
                memberUserIds: ["@alice:example.org", "@telegrambot:example.org"],
                isDirect: true,
                joinedMembersCount: 2
            )
        )
        // A room with a ghost user is a real conversation, not a bot room.
        XCTAssertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName: "WhatsApp",
                memberUserIds: ["@alice:example.org", "@whatsapp_123:example.org"],
                isDirect: true,
                joinedMembersCount: 2
            )
        )
        // Rooms with > 2 members are never management rooms.
        XCTAssertFalse(
            BridgeNetworkDetector.isBridgeBotRoom(
                displayName: "WhatsApp Bridge Bot",
                memberUserIds: ["@alice:example.org", "@whatsappbot:example.org", "@bob:example.org"],
                isDirect: false,
                joinedMembersCount: 3
            )
        )
    }

    func testUserIdClassifiers() {
        XCTAssertTrue(BridgeNetworkDetector.isBridgeUserId("@whatsapp_123:example.org", homeserverDomain: "example.org"))
        XCTAssertFalse(BridgeNetworkDetector.isBridgeUserId("@whatsapp_123:other.org", homeserverDomain: "example.org"))
        XCTAssertTrue(BridgeNetworkDetector.isBridgeBotUserId("@telegrambot:example.org", homeserverDomain: "example.org"))
        XCTAssertFalse(BridgeNetworkDetector.isBridgeBotUserId("@telegram_42:example.org", homeserverDomain: "example.org"))
        XCTAssertEqual(
            BridgeNetworkDetector.detectBridgeGhostNetwork("@telegram_42:example.org", homeserverDomain: "example.org"),
            .telegram
        )
        XCTAssertNil(
            BridgeNetworkDetector.detectBridgeGhostNetwork("@telegrambot:example.org", homeserverDomain: "example.org")
        )
    }
}

import XCTest
@testable import ConfluoCore

final class OwnBridgeGhostTests: XCTestCase {
    func testFindsOwnBridgeGhostAcrossDistinctDms() {
        let byNet: [BridgeNetwork: [Set<String>]] = [
            .whatsapp: [
                ["@whatsapp_39333:hs", "@whatsapp_barbara:hs"],
                ["@whatsapp_39333:hs", "@whatsapp_pietro:hs"],
                ["@whatsapp_39333:hs", "@whatsapp_pietro:hs"],
            ]
        ]
        XCTAssertEqual(
            BridgeNetworkDetector.findOwnBridgeGhostIds(byNet),
            ["@whatsapp_39333:hs"]
        )
    }

    func testFindsMultipleOwnBridgeGhostsForSameNetwork() {
        let byNet: [BridgeNetwork: [Set<String>]] = [
            .whatsapp: [
                ["@whatsapp_39333:hs", "@whatsapp_barbara:hs"],
                ["@whatsapp_39333:hs", "@whatsapp_pietro:hs"],
                ["@whatsapp_lid-108293355778217:hs", "@whatsapp_carlo:hs"],
                ["@whatsapp_lid-108293355778217:hs", "@whatsapp_davide:hs"],
            ]
        ]
        XCTAssertEqual(
            BridgeNetworkDetector.findOwnBridgeGhostIds(byNet),
            ["@whatsapp_39333:hs", "@whatsapp_lid-108293355778217:hs"]
        )
    }

    func testIgnoresStrictSubsetDuplicateRoomWhereOnlyPeerSpoke() {
        let byNet: [BridgeNetwork: [Set<String>]] = [
            .vinted: [
                ["@vinted_peer:hs"],
                ["@vinted_me:hs", "@vinted_peer:hs"],
            ]
        ]
        XCTAssertTrue(BridgeNetworkDetector.findOwnBridgeGhostIds(byNet).isEmpty)
    }

    func testDetectsCustomBridgeSelfGhostByTuDisplayName() {
        XCTAssertTrue(
            BridgeNetworkDetector.isOwnCustomBridgeGhost(
                "@vinted_12345:hs",
                displayName: "Tu",
                homeserverDomain: "hs"
            )
        )
        XCTAssertFalse(
            BridgeNetworkDetector.isOwnCustomBridgeGhost(
                "@whatsapp_12345:hs",
                displayName: "Tu",
                homeserverDomain: "hs"
            )
        )
    }
}

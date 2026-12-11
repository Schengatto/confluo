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

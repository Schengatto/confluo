import XCTest
@testable import ConfluoCore

final class RecoveryKeyAndPushTests: XCTestCase {
    func testRecoveryKeyValidatorAcceptsValidMatrixKey() {
        let validKey = "EsTb 2345 6789 ABCD EFGH JKLM NPQR STUV WXYZ abcd efgh ijkm"
        let normalized = RecoveryKeyValidator.normalizeAndValidate(validKey)
        XCTAssertNotNil(normalized)
        XCTAssertEqual(normalized?.count, 48)
        XCTAssertEqual(RecoveryKeyValidator.formatGrouped(normalized!), validKey)
    }

    func testRecoveryKeyValidatorRejectsInvalidKeys() {
        XCTAssertNil(RecoveryKeyValidator.normalizeAndValidate(""))
        XCTAssertNil(RecoveryKeyValidator.normalizeAndValidate("too-short"))
        // Wrong prefix (must start with Es)
        XCTAssertNil(RecoveryKeyValidator.normalizeAndValidate("XxTb23456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkm"))
        // Contains invalid Base58 character '0' / 'O' / 'I' / 'l'
        XCTAssertNil(RecoveryKeyValidator.normalizeAndValidate("Es0OIl456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkm"))
    }

    func testAPNsPushRegistrarBuildsValidPayload() throws {
        let token = Data([0x01, 0x02, 0x03, 0x04])
        let payload = try APNsPushRegistrar.buildRegisterPayload(
            deviceToken: token,
            gatewayURL: "https://sygnal.example.org/",
            appId: "it.farnararo.confluo.ios",
            appDisplayName: "Confluo",
            deviceDisplayName: "iPhone"
        )

        XCTAssertEqual(payload["pushkey"] as? String, token.base64EncodedString())
        XCTAssertEqual(payload["kind"] as? String, "http")
        XCTAssertEqual(payload["app_id"] as? String, "it.farnararo.confluo.ios")
        let data = try XCTUnwrap(payload["data"] as? [String: String])
        XCTAssertEqual(data["url"], "https://sygnal.example.org/_matrix/push/v1/notify")
        XCTAssertEqual(data["format"], "event_id_only")
    }

    func testAPNsPushRegistrarRejectsHttpOrEmptyToken() {
        XCTAssertThrowsError(
            try APNsPushRegistrar.buildRegisterPayload(
                deviceToken: Data(),
                gatewayURL: "https://sygnal.example.org",
                appId: "it.farnararo.confluo.ios",
                appDisplayName: "Confluo",
                deviceDisplayName: "iPhone"
            )
        )
        XCTAssertThrowsError(
            try APNsPushRegistrar.buildRegisterPayload(
                deviceToken: Data([0xAA, 0xBB]),
                gatewayURL: "http://insecure.example.org",
                appId: "it.farnararo.confluo.ios",
                appDisplayName: "Confluo",
                deviceDisplayName: "iPhone"
            )
        )
    }
}

import ConfluoCore
import XCTest

final class PairingUriTests: XCTestCase {
    func testRoundtripAndExpiry() throws {
        let uri = try PairingUri.build(
            homeserver: "https://u-123.relay.confluo.app/",
            username: "lorenzo",
            loginToken: "tok_abc",
            pushUrl: "https://u-123.relay.confluo.app/_confluo/push/",
            ttlSeconds: 300,
            nowEpochSec: 1_700_000_000
        )
        XCTAssertTrue(uri.hasPrefix("confluo://pair?"))

        let parsed = try PairingUri.parse(uri, nowEpochSec: 1_700_000_120)
        XCTAssertEqual(parsed.homeserver, "https://u-123.relay.confluo.app")
        XCTAssertEqual(parsed.username, "lorenzo")
        XCTAssertEqual(parsed.loginToken, "tok_abc")
        XCTAssertEqual(parsed.pushUrl, "https://u-123.relay.confluo.app/_confluo/push")

        XCTAssertThrowsError(try PairingUri.parse(uri, nowEpochSec: 1_700_000_500)) { err in
            XCTAssertEqual(err as? PairingError, .expired)
        }
    }

    func testRejectsInsecureHomeserver() {
        XCTAssertThrowsError(
            try PairingUri.build(homeserver: "http://evil.example.com", username: "lorenzo")
        ) { err in
            XCTAssertEqual(err as? PairingError, .insecureHomeserver)
        }
    }

    func testSetupCommandBuildsRelayAndSSH() {
        let req = BackendSetupRequest(
            target: .sshRemote(destination: "user@nas", remoteScript: "~/confluo/backend/confluo_setup.py"),
            accessMode: .relay,
            adminUser: "lorenzo",
            profiles: ["whatsapp", "push"]
        )
        let cmd = BackendSetupRunner.buildCommand(for: req)
        XCTAssertEqual(cmd.executable, "/usr/bin/ssh")
        XCTAssertTrue(cmd.arguments.last?.contains("'--access-mode' 'relay'") == true)
    }
}

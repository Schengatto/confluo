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
            profiles: ["whatsapp", "signal"]
        )
        let cmd = BackendSetupRunner.buildCommand(for: req)
        XCTAssertEqual(cmd.executable, "/usr/bin/ssh")
        XCTAssertTrue(cmd.arguments.last?.contains("'--access-mode' 'relay'") == true)
    }

    func testDockerProfileMappingAndAddProfileCommand() {
        XCTAssertEqual(BackendSetupRunner.dockerProfile(for: .whatsapp), "whatsapp")
        XCTAssertEqual(BackendSetupRunner.dockerProfile(for: .messenger), "meta")
        XCTAssertEqual(BackendSetupRunner.dockerProfile(for: .subito), "custom")
        XCTAssertEqual(BackendSetupRunner.dockerProfile(for: .claude), "ai")
        XCTAssertNil(BackendSetupRunner.dockerProfile(for: .matrix))

        let local = BackendSetupRunner.buildAddProfileCommand(
            target: .localDocker(scriptPath: "backend/confluo_setup.py"),
            profile: "signal"
        )
        XCTAssertEqual(local.executable, "/usr/bin/env")
        XCTAssertTrue(local.arguments.contains("--add-profile"))
        XCTAssertTrue(local.arguments.contains("signal"))

        let ssh = BackendSetupRunner.buildAddProfileCommand(
            target: .sshRemote(destination: "user@nas", remoteScript: "~/confluo/backend/confluo_setup.py"),
            profile: "instagram"
        )
        XCTAssertEqual(ssh.executable, "/usr/bin/ssh")
        XCTAssertTrue(ssh.arguments.last?.contains("'--add-profile' 'instagram'") == true)

        let tg = BackendSetupRunner.buildAddProfileCommand(
            target: .localDocker(scriptPath: "backend/confluo_setup.py"),
            profile: "telegram",
            telegramApiId: "123456",
            telegramApiHash: "abcdef1234"
        )
        XCTAssertTrue(tg.arguments.contains("--telegram-api-id"))
        XCTAssertTrue(tg.arguments.contains("123456"))
        XCTAssertTrue(tg.arguments.contains("--telegram-api-hash"))
        XCTAssertTrue(tg.arguments.contains("abcdef1234"))
    }

    func testValidatesTelegramApiCredentials() {
        XCTAssertNotNil(BackendSetupRunner.validateTelegramCredentials(apiId: "", apiHash: "abc"))
        XCTAssertNotNil(BackendSetupRunner.validateTelegramCredentials(apiId: "12a4", apiHash: "abc"))
        XCTAssertNotNil(BackendSetupRunner.validateTelegramCredentials(apiId: "12345", apiHash: ""))
        XCTAssertNotNil(BackendSetupRunner.validateTelegramCredentials(apiId: "12345", apiHash: "ab cd"))
        XCTAssertNil(BackendSetupRunner.validateTelegramCredentials(apiId: " 12345 ", apiHash: " deadbeef "))
    }
}

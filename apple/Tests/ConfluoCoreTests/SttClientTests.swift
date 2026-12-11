import Foundation
import XCTest
@testable import ConfluoCore

final class SttClientTests: XCTestCase {
    func testResolveBaseURLUsesHomeserverOrOverride() {
        XCTAssertEqual(
            SttClient.resolveBaseURL(homeserverURL: "https://matrix.example.com/"),
            "https://matrix.example.com/_confluo/stt"
        )
        XCTAssertEqual(
            SttClient.resolveBaseURL(
                homeserverURL: "https://matrix.example.com",
                overrideURL: "http://192.168.1.10:8092/"
            ),
            "http://192.168.1.10:8092"
        )
    }

    func testResolveBaseURLRejectsOverridesThatWouldLeakTheToken() {
        let hs = "https://matrix.example.com"
        for bad in [
            "https://stt.thirdparty.com",
            "http://matrix.example.com/_confluo/stt",
            "https://user@matrix.example.com",
            "ftp://192.168.1.10",
            "http://8.8.8.8:8092",
            "https://matrix.example.com.evil.com",
            "https://box.tail1234.ts.net",
        ] {
            XCTAssertEqual(SttClient.resolveBaseURL(homeserverURL: hs, overrideURL: bad), "", bad)
        }
    }

    func testResolveBaseURLAcceptsHomeserverHostAndLocalNetwork() {
        let hs = "https://matrix.example.com"
        for good in [
            "https://matrix.example.com:8443/stt",
            "http://10.0.0.5:8092",
            "http://100.100.1.2:8092",
            "http://localhost:8092",
            "http://[fd00::1]:8092",
        ] {
            XCTAssertEqual(SttClient.resolveBaseURL(homeserverURL: hs, overrideURL: good), good, good)
        }
    }

    func testBuildMultipartBodyIncludesEventIdAndAudioBytes() {
        let body = SttClient.buildMultipartBody(
            boundary: "TESTBOUNDARY",
            audioData: Data("hello-audio".utf8),
            filename: "voice.m4a",
            mimeType: "audio/mp4",
            eventId: "$ev1"
        )
        let text = String(data: body, encoding: .utf8) ?? ""
        XCTAssertTrue(text.contains("name=\"event_id\""))
        XCTAssertTrue(text.contains("$ev1"))
        XCTAssertTrue(text.contains("filename=\"voice.m4a\""))
        XCTAssertTrue(text.contains("Content-Type: audio/mp4"))
        XCTAssertTrue(text.contains("hello-audio"))
    }
}

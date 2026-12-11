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
                overrideURL: "http://192.0.2.10:8092/"
            ),
            "http://192.0.2.10:8092"
        )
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

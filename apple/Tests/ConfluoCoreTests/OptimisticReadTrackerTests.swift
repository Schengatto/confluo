import Foundation
import XCTest
@testable import ConfluoCore

final class OptimisticReadTrackerTests: XCTestCase {
    func testSuppressesUnreadUntilServerConfirmsRead() {
        var now = Date(timeIntervalSince1970: 100)
        let tracker = OptimisticReadTracker(ttl: 15, clock: { now })

        tracker.markRead(roomId: "!a", lastTimestampMs: 5_000, unreadCount: 3)

        XCTAssertTrue(tracker.shouldSuppressUnread(roomId: "!a", rawUnreadCount: 3, rawIsMarkedUnread: false, lastTimestampMs: 5_000))
        XCTAssertTrue(tracker.shouldSuppressUnread(roomId: "!a", rawUnreadCount: 0, rawIsMarkedUnread: true, lastTimestampMs: 5_000))

        // Server confirms read: suppression ends.
        XCTAssertFalse(tracker.shouldSuppressUnread(roomId: "!a", rawUnreadCount: 0, rawIsMarkedUnread: false, lastTimestampMs: 5_000))
        XCTAssertFalse(tracker.shouldSuppressUnread(roomId: "!a", rawUnreadCount: 1, rawIsMarkedUnread: false, lastTimestampMs: 5_000))
    }

    func testStopsSuppressingWhenNewerMessageOrHigherCountArrives() {
        let tracker = OptimisticReadTracker(ttl: 15, clock: { Date(timeIntervalSince1970: 100) })

        tracker.markRead(roomId: "!a", lastTimestampMs: 5_000, unreadCount: 2)
        XCTAssertFalse(tracker.shouldSuppressUnread(roomId: "!a", rawUnreadCount: 1, rawIsMarkedUnread: false, lastTimestampMs: 5_001))

        tracker.markRead(roomId: "!b", lastTimestampMs: 5_000, unreadCount: 2)
        tracker.markRead(roomId: "!b", lastTimestampMs: 5_000, unreadCount: 0)
        XCTAssertTrue(tracker.shouldSuppressUnread(roomId: "!b", rawUnreadCount: 2, rawIsMarkedUnread: false, lastTimestampMs: 5_000))
        XCTAssertFalse(tracker.shouldSuppressUnread(roomId: "!b", rawUnreadCount: 3, rawIsMarkedUnread: false, lastTimestampMs: 5_000))
    }

    func testExpiresAfterTTLAndClears() {
        var now = Date(timeIntervalSince1970: 100)
        let tracker = OptimisticReadTracker(ttl: 15, clock: { now })

        tracker.markRead(roomId: "!a", lastTimestampMs: 5_000, unreadCount: 2)
        now = now.addingTimeInterval(14.9)
        XCTAssertTrue(tracker.shouldSuppressUnread(roomId: "!a", rawUnreadCount: 2, rawIsMarkedUnread: false, lastTimestampMs: 5_000))

        now = now.addingTimeInterval(0.2)
        XCTAssertFalse(tracker.shouldSuppressUnread(roomId: "!a", rawUnreadCount: 2, rawIsMarkedUnread: false, lastTimestampMs: 5_000))

        tracker.markRead(roomId: "!b", lastTimestampMs: 5_000, unreadCount: 1)
        tracker.clear(roomId: "!b")
        XCTAssertFalse(tracker.shouldSuppressUnread(roomId: "!b", rawUnreadCount: 1, rawIsMarkedUnread: false, lastTimestampMs: 5_000))
    }
}

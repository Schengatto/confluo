import Foundation

/// Tracks rooms the user just opened or marked as read so an in-flight `/sync`
/// response cannot briefly restore a stale unread badge before the homeserver
/// echoes back the read receipt.
public final class OptimisticReadTracker {
    public static let defaultTTL: TimeInterval = 15.0

    private struct Entry {
        let readAtLastTimestampMs: Int64
        let readAtUnreadCount: Int
        let expiresAt: Date
    }

    private let ttl: TimeInterval
    private let clock: () -> Date
    private var entries: [String: Entry] = [:]

    public init(
        ttl: TimeInterval = OptimisticReadTracker.defaultTTL,
        clock: @escaping () -> Date = Date.init
    ) {
        self.ttl = ttl
        self.clock = clock
    }

    public func markRead(roomId: String, lastTimestampMs: Int64, unreadCount: Int) {
        let now = clock()
        let normalizedUnread = max(0, unreadCount)
        if let existing = entries[roomId],
           now < existing.expiresAt,
           lastTimestampMs <= existing.readAtLastTimestampMs {
            entries[roomId] = Entry(
                readAtLastTimestampMs: existing.readAtLastTimestampMs,
                readAtUnreadCount: max(existing.readAtUnreadCount, normalizedUnread),
                expiresAt: now.addingTimeInterval(ttl)
            )
        } else {
            entries[roomId] = Entry(
                readAtLastTimestampMs: lastTimestampMs,
                readAtUnreadCount: normalizedUnread,
                expiresAt: now.addingTimeInterval(ttl)
            )
        }
    }

    public func clear(roomId: String) {
        entries.removeValue(forKey: roomId)
    }

    public func clearAll() {
        entries.removeAll()
    }

    public func shouldSuppressUnread(
        roomId: String,
        rawUnreadCount: Int,
        rawIsMarkedUnread: Bool,
        lastTimestampMs: Int64
    ) -> Bool {
        guard let entry = entries[roomId] else { return false }
        let now = clock()
        if now >= entry.expiresAt {
            entries.removeValue(forKey: roomId)
            return false
        }
        if rawUnreadCount <= 0 && !rawIsMarkedUnread {
            entries.removeValue(forKey: roomId)
            return false
        }
        if lastTimestampMs > entry.readAtLastTimestampMs || rawUnreadCount > entry.readAtUnreadCount {
            entries.removeValue(forKey: roomId)
            return false
        }
        return true
    }
}

using System.Collections.Concurrent;

namespace Confluo.Core.ViewModels;

/// <summary>
/// Tracks rooms the user just opened or marked as read so an in-flight /sync response
/// cannot temporarily restore stale unread badges before the homeserver confirms the read receipt.
/// </summary>
public sealed class OptimisticReadTracker
{
    public static readonly TimeSpan DefaultTtl = TimeSpan.FromSeconds(15);

    private readonly record struct Entry(
        long ReadAtLastTimestampMs,
        int ReadAtUnreadCount,
        DateTimeOffset ExpiresAt);

    private readonly TimeSpan _ttl;
    private readonly Func<DateTimeOffset> _clock;
    private readonly ConcurrentDictionary<string, Entry> _entries = new(StringComparer.Ordinal);

    public OptimisticReadTracker(TimeSpan? ttl = null, Func<DateTimeOffset>? clock = null)
    {
        _ttl = ttl ?? DefaultTtl;
        _clock = clock ?? (() => DateTimeOffset.UtcNow);
    }

    public void MarkRead(string roomId, long lastTimestampMs, int unreadCount)
    {
        var now = _clock();
        var normalizedUnread = Math.Max(0, unreadCount);
        _entries.AddOrUpdate(
            roomId,
            _ => new Entry(lastTimestampMs, normalizedUnread, now + _ttl),
            (_, existing) =>
            {
                if (now < existing.ExpiresAt && lastTimestampMs <= existing.ReadAtLastTimestampMs)
                {
                    return new Entry(
                        existing.ReadAtLastTimestampMs,
                        Math.Max(existing.ReadAtUnreadCount, normalizedUnread),
                        now + _ttl);
                }

                return new Entry(lastTimestampMs, normalizedUnread, now + _ttl);
            });
    }

    public void Clear(string roomId) => _entries.TryRemove(roomId, out _);

    public void ClearAll() => _entries.Clear();

    public bool ShouldSuppressUnread(
        string roomId,
        int rawUnreadCount,
        bool rawIsMarkedUnread,
        long lastTimestampMs)
    {
        if (!_entries.TryGetValue(roomId, out var entry))
        {
            return false;
        }

        var now = _clock();
        if (now >= entry.ExpiresAt ||
            (rawUnreadCount <= 0 && !rawIsMarkedUnread) ||
            lastTimestampMs > entry.ReadAtLastTimestampMs ||
            rawUnreadCount > entry.ReadAtUnreadCount)
        {
            _entries.TryRemove(new KeyValuePair<string, Entry>(roomId, entry));
            return false;
        }

        return true;
    }
}

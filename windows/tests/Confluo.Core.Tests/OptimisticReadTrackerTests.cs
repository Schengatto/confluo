using Confluo.Core.ViewModels;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class OptimisticReadTrackerTests
{
    [Fact]
    public void SuppressesUnreadUntilServerConfirmsRead()
    {
        var now = new DateTimeOffset(2026, 12, 11, 10, 0, 0, TimeSpan.Zero);
        var tracker = new OptimisticReadTracker(TimeSpan.FromSeconds(15), () => now);

        tracker.MarkRead("!a", lastTimestampMs: 5_000, unreadCount: 3);

        Assert.True(tracker.ShouldSuppressUnread("!a", rawUnreadCount: 3, rawIsMarkedUnread: false, lastTimestampMs: 5_000));
        Assert.True(tracker.ShouldSuppressUnread("!a", rawUnreadCount: 0, rawIsMarkedUnread: true, lastTimestampMs: 5_000));

        // Server confirms read: suppression ends.
        Assert.False(tracker.ShouldSuppressUnread("!a", rawUnreadCount: 0, rawIsMarkedUnread: false, lastTimestampMs: 5_000));
        Assert.False(tracker.ShouldSuppressUnread("!a", rawUnreadCount: 1, rawIsMarkedUnread: false, lastTimestampMs: 5_000));
    }

    [Fact]
    public void StopsSuppressingOnNewerTimestampOrIncreasedCount()
    {
        var now = new DateTimeOffset(2026, 12, 11, 10, 0, 0, TimeSpan.Zero);
        var tracker = new OptimisticReadTracker(TimeSpan.FromSeconds(15), () => now);

        tracker.MarkRead("!a", lastTimestampMs: 5_000, unreadCount: 2);
        Assert.False(tracker.ShouldSuppressUnread("!a", rawUnreadCount: 1, rawIsMarkedUnread: false, lastTimestampMs: 5_001));

        tracker.MarkRead("!b", lastTimestampMs: 5_000, unreadCount: 2);
        tracker.MarkRead("!b", lastTimestampMs: 5_000, unreadCount: 0);
        Assert.True(tracker.ShouldSuppressUnread("!b", rawUnreadCount: 2, rawIsMarkedUnread: false, lastTimestampMs: 5_000));
        Assert.False(tracker.ShouldSuppressUnread("!b", rawUnreadCount: 3, rawIsMarkedUnread: false, lastTimestampMs: 5_000));
    }

    [Fact]
    public void ExpiresAfterTtlAndClears()
    {
        var now = new DateTimeOffset(2026, 12, 11, 10, 0, 0, TimeSpan.Zero);
        var tracker = new OptimisticReadTracker(TimeSpan.FromSeconds(15), () => now);

        tracker.MarkRead("!a", lastTimestampMs: 5_000, unreadCount: 2);
        now = now.AddSeconds(14.9);
        Assert.True(tracker.ShouldSuppressUnread("!a", rawUnreadCount: 2, rawIsMarkedUnread: false, lastTimestampMs: 5_000));

        now = now.AddSeconds(0.2);
        Assert.False(tracker.ShouldSuppressUnread("!a", rawUnreadCount: 2, rawIsMarkedUnread: false, lastTimestampMs: 5_000));

        tracker.MarkRead("!b", lastTimestampMs: 5_000, unreadCount: 1);
        tracker.Clear("!b");
        Assert.False(tracker.ShouldSuppressUnread("!b", rawUnreadCount: 1, rawIsMarkedUnread: false, lastTimestampMs: 5_000));
    }
}

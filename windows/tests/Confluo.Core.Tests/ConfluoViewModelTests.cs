using Confluo.Core.Matrix;
using Confluo.Core.Models;
using Confluo.Core.Security;
using Confluo.Core.ViewModels;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class ConfluoViewModelTests
{
    private sealed class InMemoryCredentialStore : ICredentialStore
    {
        public SessionCredentials? Stored { get; private set; }

        public Task<SessionCredentials?> LoadAsync(CancellationToken cancellationToken = default) =>
            Task.FromResult(Stored);

        public Task SaveAsync(SessionCredentials credentials, CancellationToken cancellationToken = default)
        {
            Stored = credentials;
            return Task.CompletedTask;
        }

        public Task ClearAsync(CancellationToken cancellationToken = default)
        {
            Stored = null;
            return Task.CompletedTask;
        }
    }

    private sealed class FakeMatrixClient : IMatrixClient
    {
        public SessionCredentials? CurrentSession { get; private set; }
        public List<(string RoomId, string Body)> SentMessages { get; } = new();
        public List<(string RoomId, string Tag)> AddedTags { get; } = new();

        public Task<string> ResolveHomeserverUrlAsync(string input, CancellationToken cancellationToken = default) =>
            Task.FromResult(MatrixHttpClient.NormalizeHomeserverInput(input));

        public Task<SessionCredentials> LoginAsync(
            string homeserverInput,
            string username,
            string password,
            string deviceDisplayName = "Confluo Windows",
            CancellationToken cancellationToken = default)
        {
            CurrentSession = new SessionCredentials("https://matrix.example.org", "@me:example.org", "tok_123", "DEV1");
            return Task.FromResult(CurrentSession);
        }

        public void RestoreSession(SessionCredentials credentials) => CurrentSession = credentials;

        public Task LogoutAsync(CancellationToken cancellationToken = default)
        {
            CurrentSession = null;
            return Task.CompletedTask;
        }

        public Func<string?, int, CancellationToken, Task<SyncResult>>? SyncHandler { get; set; }

        public Task<SyncResult> SyncAsync(string? sinceToken, int timeoutMs = 25000, CancellationToken cancellationToken = default) =>
            SyncHandler is not null
                ? SyncHandler(sinceToken, timeoutMs, cancellationToken)
                : Task.FromResult(new SyncResult("batch_1", Array.Empty<RoomSyncUpdate>(), Array.Empty<string>(), Array.Empty<string>()));

        public Task<RoomTimelinePage> GetRoomMessagesAsync(string roomId, string? fromToken = null, int limit = 50, CancellationToken cancellationToken = default) =>
            Task.FromResult(new RoomTimelinePage(roomId, Array.Empty<ChatMessage>(), null));

        public Task<string> SendTextMessageAsync(
            string roomId,
            string body,
            string? replyToEventId = null,
            string? replyToSender = null,
            string? replyToBody = null,
            CancellationToken cancellationToken = default)
        {
            SentMessages.Add((roomId, body));
            return Task.FromResult($"$sent_{SentMessages.Count}");
        }

        public Task<string> EditMessageAsync(string roomId, string originalEventId, string newBody, CancellationToken cancellationToken = default) =>
            Task.FromResult("$edit_1");

        public Task RedactMessageAsync(string roomId, string eventId, string? reason = null, CancellationToken cancellationToken = default) =>
            Task.CompletedTask;

        public Task<string> SendReactionAsync(string roomId, string targetEventId, string emoji, CancellationToken cancellationToken = default) =>
            Task.FromResult("$react_1");

        public Task<MediaUploadResult> UploadMediaAsync(Stream content, string contentType, string fileName, CancellationToken cancellationToken = default) =>
            Task.FromResult(new MediaUploadResult("mxc://example.org/file1", "https://matrix.example.org/_matrix/media/v3/download/example.org/file1"));

        public Task<string> SendMediaMessageAsync(string roomId, string mxcUri, string fileName, string contentType, long sizeBytes, MessageKind kind, CancellationToken cancellationToken = default) =>
            Task.FromResult("$media_1");

        public Task<byte[]?> DownloadMediaAsync(string mxcUri, CancellationToken cancellationToken = default) =>
            Task.FromResult<byte[]?>(null);

        public string? ResolveMxcHttpUrl(string? mxcUri, int? width = null, int? height = null) => null;

        public Task MarkRoomReadAsync(string roomId, string latestEventId, CancellationToken cancellationToken = default) =>
            Task.CompletedTask;

        public Task SendTypingAsync(string roomId, bool isTyping, int timeoutMs = 15000, CancellationToken cancellationToken = default) =>
            Task.CompletedTask;

        public Task SetRoomTagAsync(string roomId, string tag, double order = 0.5, CancellationToken cancellationToken = default)
        {
            AddedTags.Add((roomId, tag));
            return Task.CompletedTask;
        }

        public Task RemoveRoomTagAsync(string roomId, string tag, CancellationToken cancellationToken = default) =>
            Task.CompletedTask;

        public Task<IReadOnlyList<UserSearchHit>> SearchUsersAsync(string query, int limit = 20, CancellationToken cancellationToken = default) =>
            Task.FromResult<IReadOnlyList<UserSearchHit>>(Array.Empty<UserSearchHit>());

        public Task<string> CreateDirectRoomAsync(string targetUserId, CancellationToken cancellationToken = default) =>
            Task.FromResult("!dm_new:example.org");

        public Task JoinRoomAsync(string roomIdOrAlias, CancellationToken cancellationToken = default) =>
            Task.CompletedTask;

        public Task LeaveRoomAsync(string roomId, CancellationToken cancellationToken = default) =>
            Task.CompletedTask;

        public Task ForgetRoomAsync(string roomId, CancellationToken cancellationToken = default) =>
            Task.CompletedTask;

        public void Dispose()
        {
        }
    }

    private static RoomSyncUpdate MakeRoom(
        string id,
        string name,
        BridgeNetwork network,
        long timestampMs,
        int unread = 0,
        bool pinned = false,
        bool archived = false,
        bool isBotRoom = false)
    {
        var summary = new ChatRoomSummary(
            Id: id,
            DisplayName: name,
            LastMessage: $"Ultimo messaggio da {name}",
            LastTimestampMs: timestampMs,
            UnreadCount: unread,
            IsMarkedUnread: false,
            IsEncrypted: true,
            IsDirect: true,
            IsPinned: pinned,
            IsLowPriority: archived,
            Network: network,
            AvatarUrl: null,
            IsBridgeBotRoom: isBotRoom,
            MemberUserIds: new[] { "@me:example.org" });

        return new RoomSyncUpdate(summary, Array.Empty<ChatMessage>(), null, Array.Empty<string>());
    }

    [Fact]
    public void FilteringAndSorting_OrdersPinnedFirstAndFiltersTabsNetworksAndSearch()
    {
        using var vm = new ConfluoViewModel(new FakeMatrixClient(), new InMemoryCredentialStore());
        vm.ApplySyncResult(new SyncResult(
            NextBatch: "b1",
            JoinedRooms: new[]
            {
                MakeRoom("!r1", "Marco", BridgeNetwork.WhatsApp, 1000, unread: 2, pinned: false),
                MakeRoom("!r2", "Anna", BridgeNetwork.Telegram, 500, unread: 0, pinned: true),
                MakeRoom("!r3", "Vecchia Chat", BridgeNetwork.Signal, 2000, unread: 0, archived: true),
                MakeRoom("!bot", "WhatsApp bridge bot", BridgeNetwork.WhatsApp, 3000, isBotRoom: true),
            },
            InvitedRoomIds: Array.Empty<string>(),
            LeftRoomIds: Array.Empty<string>()));

        // Inbox excludes archived and bot rooms; pinned comes first despite older timestamp.
        Assert.Equal(new[] { "!r2", "!r1" }, vm.FilteredRooms.Select(r => r.Id).ToArray());
        Assert.Equal(2, vm.TotalUnreadCount);

        // Unread tab.
        vm.SelectedTab = InboxTab.Unread;
        Assert.Equal(new[] { "!r1" }, vm.FilteredRooms.Select(r => r.Id).ToArray());

        // Archive tab.
        vm.SelectedTab = InboxTab.Archive;
        Assert.Equal(new[] { "!r3" }, vm.FilteredRooms.Select(r => r.Id).ToArray());

        // Back to Inbox + network filter.
        vm.SelectedTab = InboxTab.Inbox;
        vm.SelectedNetworkFilter = BridgeNetwork.WhatsApp;
        Assert.Equal(new[] { "!r1" }, vm.FilteredRooms.Select(r => r.Id).ToArray());

        // Search filter.
        vm.SelectedNetworkFilter = null;
        vm.SearchQuery = "Anna";
        Assert.Equal(new[] { "!r2" }, vm.FilteredRooms.Select(r => r.Id).ToArray());
    }

    [Fact]
    public async Task SendCurrentMessage_SendsAndAppendsToActiveRoom()
    {
        var fake = new FakeMatrixClient();
        using var vm = new ConfluoViewModel(fake, new InMemoryCredentialStore());
        var roomUpdate = MakeRoom("!r1", "Marco", BridgeNetwork.WhatsApp, 1000);
        vm.ApplySyncResult(new SyncResult("b1", new[] { roomUpdate }, Array.Empty<string>(), Array.Empty<string>()));

        await vm.SelectRoomAsync(vm.FilteredRooms[0]);
        vm.ComposerText = "Ciao Marco!";
        await vm.SendCurrentMessageAsync();

        Assert.Single(fake.SentMessages);
        Assert.Equal(("!r1", "Ciao Marco!"), fake.SentMessages[0]);
        Assert.Equal(string.Empty, vm.ComposerText);
        Assert.Single(vm.ActiveMessages);
        Assert.Equal("Ciao Marco!", vm.ActiveMessages[0].Body);
        Assert.Equal(SendStatus.Sent, vm.ActiveMessages[0].SendStatus);
    }

    [Fact]
    public async Task TogglePinAndArchive_UpdatesTagsAndCollections()
    {
        var fake = new FakeMatrixClient();
        using var vm = new ConfluoViewModel(fake, new InMemoryCredentialStore());
        vm.ApplySyncResult(new SyncResult(
            "b1",
            new[] { MakeRoom("!r1", "Marco", BridgeNetwork.WhatsApp, 1000) },
            Array.Empty<string>(),
            Array.Empty<string>()));

        await vm.TogglePinRoomAsync(vm.FilteredRooms[0]);
        Assert.Contains(("!r1", "m.favourite"), fake.AddedTags);
        Assert.True(vm.FilteredRooms[0].IsPinned);

        await vm.ToggleArchiveRoomAsync(vm.FilteredRooms[0]);
        Assert.Contains(("!r1", "m.lowpriority"), fake.AddedTags);
        Assert.Empty(vm.FilteredRooms);

        vm.SelectedTab = InboxTab.Archive;
        Assert.Single(vm.FilteredRooms);
    }

    [Fact]
    public async Task SyncLoop_WaitsForAsyncUiDispatcherAndAdvancesNextBatchToken()
    {
        var fake = new FakeMatrixClient();
        var seenTokens = new List<string?>();
        var secondSyncStarted = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);

        using var vm = new ConfluoViewModel(fake, new InMemoryCredentialStore());
        fake.SyncHandler = (since, _, ct) =>
        {
            seenTokens.Add(since);
            if (seenTokens.Count == 1)
            {
                return Task.FromResult(new SyncResult(
                    "batch_1",
                    new[] { MakeRoom("!r1", "Marco", BridgeNetwork.WhatsApp, 1000) },
                    Array.Empty<string>(),
                    Array.Empty<string>()));
            }

            secondSyncStarted.TrySetResult(vm.FilteredRooms.Count == 1);
            return Task.Delay(Timeout.Infinite, ct).ContinueWith(
                _ => new SyncResult("batch_2", Array.Empty<RoomSyncUpdate>(), Array.Empty<string>(), Array.Empty<string>()),
                ct);
        };

        vm.UiDispatcher = action => _ = Task.Run(async () =>
        {
            await Task.Delay(40);
            action();
        });

        vm.StartSyncLoop();
        var appliedBeforeSecondSync = await secondSyncStarted.Task.WaitAsync(TimeSpan.FromSeconds(5));
        vm.StopSyncLoop();

        Assert.True(appliedBeforeSecondSync);
        Assert.Equal(new string?[] { null, "batch_1" }, seenTokens);
    }

    [Fact]
    public async Task SyncLoop_ClearsConnectionErrorBannerAfterRecovery()
    {
        var fake = new FakeMatrixClient();
        var calls = 0;
        var recovered = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);

        fake.SyncHandler = (_, _, ct) =>
        {
            calls++;
            if (calls == 1)
            {
                throw new HttpRequestException("dial tcp 172.18.0.3:8008: connect: connection refused");
            }

            if (calls == 2)
            {
                return Task.FromResult(new SyncResult("batch_recovered", Array.Empty<RoomSyncUpdate>(), Array.Empty<string>(), Array.Empty<string>()));
            }

            recovered.TrySetResult(true);
            return Task.Delay(Timeout.Infinite, ct).ContinueWith(
                _ => new SyncResult("batch_next", Array.Empty<RoomSyncUpdate>(), Array.Empty<string>(), Array.Empty<string>()),
                ct);
        };

        using var vm = new ConfluoViewModel(fake, new InMemoryCredentialStore());
        var sawConnectionError = false;
        vm.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName == nameof(ConfluoViewModel.ErrorMessage) &&
                vm.ErrorMessage?.StartsWith("Connessione persa:", StringComparison.Ordinal) == true)
            {
                sawConnectionError = true;
            }
        };

        vm.StartSyncLoop();
        await recovered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        vm.StopSyncLoop();

        Assert.True(sawConnectionError);
        Assert.Null(vm.ErrorMessage);
        Assert.Equal(SyncStatus.Running, vm.SyncStatus);
    }
}

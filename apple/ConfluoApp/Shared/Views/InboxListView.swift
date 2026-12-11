import ConfluoCore
import SwiftUI

/// Unified inbox list with segmented tabs, scrollable network chips, instant search, and room actions.
public struct InboxListView: View {
    @Bindable var store: ConfluoStore
    let onSelectRoom: (ChatRoomSummary) -> Void
    @Binding var showNewChatSheet: Bool
    var focusSearchTrigger: Int = 0

    @FocusState private var isSearchFocused: Bool

    public init(
        store: ConfluoStore,
        showNewChatSheet: Binding<Bool>,
        focusSearchTrigger: Int = 0,
        onSelectRoom: @escaping (ChatRoomSummary) -> Void
    ) {
        self.store = store
        self._showNewChatSheet = showNewChatSheet
        self.focusSearchTrigger = focusSearchTrigger
        self.onSelectRoom = onSelectRoom
    }

    public var body: some View {
        VStack(spacing: 0) {
            headerSection

            Divider()
                .overlay(ConfluoColors.divider)

            if store.filteredRooms.isEmpty {
                emptyStateView
            } else {
                roomsList
            }
        }
        .background(ConfluoColors.background)
        .onChange(of: focusSearchTrigger) { _, _ in
            isSearchFocused = true
        }
        .sheet(isPresented: $showNewChatSheet) {
            NewChatSheet(store: store) { roomId in
                showNewChatSheet = false
                if let room = store.rooms.first(where: { $0.id == roomId }) {
                    onSelectRoom(room)
                }
            }
        }
    }

    private var headerSection: some View {
        VStack(spacing: 12) {
            // Title + Sync + New Chat
            HStack(spacing: 10) {
                Text("Confluo")
                    .font(.system(size: 24, weight: .bold, design: .rounded))
                    .foregroundStyle(ConfluoColors.textPrimary)

                SyncStatusPill(status: store.syncStatus)

                Spacer()

                Button {
                    showNewChatSheet = true
                } label: {
                    Image(systemName: "square.and.pencil")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 34, height: 34)
                        .background(ConfluoGradients.violetAccent, in: Circle())
                        .shadow(color: ConfluoColors.primary.opacity(0.35), radius: 8, y: 2)
                }
                .buttonStyle(.plain)
                .help("Nuova chat")
            }

            // Search bar
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass")
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textSecondary)

                TextField("Cerca chat, contatti o reti...", text: $store.searchQuery)
                    .textFieldStyle(.plain)
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textPrimary)
                    .focused($isSearchFocused)

                if !store.searchQuery.isEmpty {
                    Button {
                        store.searchQuery = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.subheadline)
                            .foregroundStyle(ConfluoColors.textSecondary)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 12)
            .frame(height: 38)
            .background(
                RoundedRectangle(cornerRadius: 11, style: .continuous)
                    .fill(ConfluoColors.surfaceElevated)
                    .overlay(
                        RoundedRectangle(cornerRadius: 11, style: .continuous)
                            .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                    )
            )

            // Segmented Tabs
            HStack(spacing: 6) {
                ForEach(InboxTab.allCases) { tab in
                    let isSelected = store.selectedTab == tab
                    Button {
                        withAnimation(.spring(response: 0.25, dampingFraction: 0.85)) {
                            store.selectedTab = tab
                        }
                    } label: {
                        HStack(spacing: 5) {
                            Text(tab.label)
                                .font(.caption.weight(.semibold))
                            if tab == .unread && store.totalUnreadCount > 0 {
                                Text("\(store.totalUnreadCount)")
                                    .font(.system(size: 10, weight: .bold, design: .rounded))
                                    .padding(.horizontal, 5)
                                    .padding(.vertical, 1)
                                    .background(
                                        Capsule().fill(isSelected ? Color.white.opacity(0.24) : ConfluoColors.primary)
                                    )
                                    .foregroundStyle(.white)
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 7)
                        .foregroundStyle(isSelected ? .white : ConfluoColors.textSecondary)
                        .background(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .fill(isSelected ? ConfluoColors.primary : Color.clear)
                        )
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(3)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(ConfluoColors.surface)
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                    )
            )

            // Network filter chips
            if !store.activeNetworks.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 7) {
                        networkChip(title: "Tutte", color: ConfluoColors.primary, isSelected: store.selectedNetwork == nil) {
                            store.selectedNetwork = nil
                        }
                        ForEach(store.activeNetworks) { network in
                            networkChip(
                                title: network.displayName,
                                color: network.badgeColor,
                                isSelected: store.selectedNetwork == network
                            ) {
                                store.selectedNetwork = (store.selectedNetwork == network) ? nil : network
                            }
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.top, 12)
        .padding(.bottom, 10)
        .background(ConfluoColors.background)
    }

    private func networkChip(
        title: String,
        color: Color,
        isSelected: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button {
            withAnimation(.easeInOut(duration: 0.18)) {
                action()
            }
        } label: {
            HStack(spacing: 6) {
                Circle()
                    .fill(color)
                    .frame(width: 8, height: 8)
                Text(title)
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
            }
            .padding(.horizontal, 11)
            .padding(.vertical, 6)
            .foregroundStyle(isSelected ? .white : ConfluoColors.textSecondary)
            .background(
                Capsule(style: .continuous)
                    .fill(isSelected ? ConfluoColors.primaryContainer : ConfluoColors.surfaceElevated)
                    .overlay(
                        Capsule(style: .continuous)
                            .strokeBorder(
                                isSelected ? ConfluoColors.primary : ConfluoColors.divider,
                                lineWidth: 1
                            )
                    )
            )
        }
        .buttonStyle(.plain)
    }

    private var roomsList: some View {
        List {
            ForEach(store.filteredRooms) { room in
                RoomRowView(
                    room: room,
                    isSelected: store.activeRoomId == room.id
                )
                .contentShape(Rectangle())
                .onTapGesture {
                    store.selectRoom(room.id)
                    onSelectRoom(room)
                }
                .listRowBackground(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .fill(
                            store.activeRoomId == room.id
                                ? ConfluoColors.primaryContainer.opacity(0.65)
                                : Color.clear
                        )
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                )
                .listRowSeparator(.hidden)
                .listRowInsets(EdgeInsets(top: 4, leading: 10, bottom: 4, trailing: 10))
                .swipeActions(edge: .leading, allowsFullSwipe: true) {
                    Button {
                        Task { await store.togglePin(roomId: room.id) }
                    } label: {
                        Label(room.isPinned ? "Rimuovi" : "Fissa", systemImage: room.isPinned ? "pin.slash.fill" : "pin.fill")
                    }
                    .tint(ConfluoColors.primary)

                    Button {
                        store.toggleMarkUnread(roomId: room.id)
                    } label: {
                        Label(
                            room.hasUnread ? "Letta" : "Non letta",
                            systemImage: room.hasUnread ? "envelope.open.fill" : "envelope.badge.fill"
                        )
                    }
                    .tint(ConfluoColors.warning)
                }
                .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                    Button {
                        Task { await store.toggleArchive(roomId: room.id) }
                    } label: {
                        Label(
                            room.isLowPriority ? "Ripristina" : "Archivia",
                            systemImage: room.isLowPriority ? "tray.and.arrow.up.fill" : "archivebox.fill"
                        )
                    }
                    .tint(.indigo)
                }
                .contextMenu {
                    Button {
                        Task { await store.togglePin(roomId: room.id) }
                    } label: {
                        Label(room.isPinned ? "Rimuovi dai fissati" : "Fissa in alto", systemImage: room.isPinned ? "pin.slash" : "pin")
                    }

                    Button {
                        store.toggleMarkUnread(roomId: room.id)
                    } label: {
                        Label(
                            room.hasUnread ? "Segna come letta" : "Segna come non letta",
                            systemImage: room.hasUnread ? "envelope.open" : "envelope.badge"
                        )
                    }

                    Button {
                        store.toggleRoomIncognito(roomId: room.id)
                    } label: {
                        Label(
                            store.incognitoGlobal
                                ? "Incognito attivo (globale)"
                                : (store.isRoomIncognito(room.id) ? "Disattiva Incognito" : "Attiva Incognito"),
                            systemImage: "eye.slash"
                        )
                    }
                    .disabled(store.incognitoGlobal)

                    Divider()

                    Button {
                        Task { await store.toggleArchive(roomId: room.id) }
                    } label: {
                        Label(
                            room.isLowPriority ? "Ripristina in Inbox" : "Archivia",
                            systemImage: room.isLowPriority ? "tray.and.arrow.up" : "archivebox"
                        )
                    }
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(ConfluoColors.background)
    }

    private var emptyStateView: some View {
        VStack(spacing: 14) {
            Spacer()
            Image(systemName: store.selectedTab == .archive ? "archivebox" : "bubble.left.and.bubble.right")
                .font(.system(size: 38))
                .foregroundStyle(ConfluoColors.primaryBright.opacity(0.7))

            Text(emptyTitle)
                .font(.headline)
                .foregroundStyle(ConfluoColors.textPrimary)

            Text(emptySubtitle)
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.textSecondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 28)

            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var emptyTitle: String {
        if !store.searchQuery.isEmpty { return "Nessun risultato" }
        switch store.selectedTab {
        case .inbox: return "Nessuna conversazione"
        case .unread: return "Tutto letto!"
        case .archive: return "Archivio vuoto"
        }
    }

    private var emptySubtitle: String {
        if !store.searchQuery.isEmpty {
            return "Prova a cercare un altro nome o rimuovi il filtro di rete."
        }
        switch store.selectedTab {
        case .inbox: return "Avvia una nuova chat oppure collega un account nella sezione Sorgenti."
        case .unread: return "Non hai messaggi non letti al momento."
        case .archive: return "Le conversazioni archiviate compariranno qui."
        }
    }
}

private struct RoomRowView: View {
    let room: ChatRoomSummary
    let isSelected: Bool

    var body: some View {
        HStack(spacing: 13) {
            ConfluoAvatarView(
                displayName: room.displayName,
                network: room.network,
                avatarURL: nil,
                size: 52,
                showNetworkBadge: true
            )

            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    if room.isPinned {
                        Image(systemName: "pin.fill")
                            .font(.system(size: 10))
                            .foregroundStyle(ConfluoColors.primaryBright)
                    }

                    Text(room.displayName)
                        .font(.subheadline.weight(room.hasUnread ? .bold : .semibold))
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .lineLimit(1)

                    Spacer(minLength: 4)

                    Text(ConfluoDateFormatter.relativeRoomTime(ms: room.lastTimestampMs))
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(room.hasUnread ? ConfluoColors.primaryBright : ConfluoColors.textSecondary)
                }

                HStack(spacing: 8) {
                    Text(room.lastMessage.isEmpty ? "Nessun messaggio" : room.lastMessage)
                        .font(.footnote)
                        .foregroundStyle(room.hasUnread ? ConfluoColors.textPrimary.opacity(0.92) : ConfluoColors.textSecondary)
                        .lineLimit(1)

                    Spacer(minLength: 4)

                    if room.unreadCount > 0 {
                        Text(room.unreadCount > 99 ? "99+" : "\(room.unreadCount)")
                            .font(.system(size: 11, weight: .bold, design: .rounded))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Capsule().fill(ConfluoGradients.violetAccent))
                    } else if room.isMarkedUnread {
                        Circle()
                            .fill(ConfluoColors.primary)
                            .frame(width: 9, height: 9)
                    }
                }
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
    }
}

/// Sheet for searching the Matrix user directory and starting a new DM.
public struct NewChatSheet: View {
    @Bindable var store: ConfluoStore
    let onCreated: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var query: String = ""
    @State private var isCreating: Bool = false

    public init(store: ConfluoStore, onCreated: @escaping (String) -> Void) {
        self.store = store
        self.onCreated = onCreated
    }

    public var body: some View {
        NavigationStack {
            VStack(spacing: 14) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .foregroundStyle(ConfluoColors.textSecondary)
                    TextField("Cerca utente o @id:dominio...", text: $query)
                        .textFieldStyle(.plain)
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .autocorrectionDisabled(true)
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        #endif
                        .onChange(of: query) { _, newValue in
                            Task { await store.searchUsers(query: newValue) }
                        }
                }
                .padding(.horizontal, 12)
                .frame(height: 42)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(ConfluoColors.surfaceElevated)
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                        )
                )
                .padding(.horizontal, 16)
                .padding(.top, 8)

                if query.hasPrefix("@"), query.contains(":") {
                    Button {
                        startDM(with: query.trimmingCharacters(in: .whitespacesAndNewlines))
                    } label: {
                        HStack {
                            Image(systemName: "paperplane.fill")
                                .foregroundStyle(ConfluoColors.primaryBright)
                            Text("Avvia chat con \(query)")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(ConfluoColors.textPrimary)
                            Spacer()
                        }
                        .padding(12)
                        .background(ConfluoColors.surfaceElevated, in: RoundedRectangle(cornerRadius: 12))
                        .padding(.horizontal, 16)
                    }
                    .buttonStyle(.plain)
                    .disabled(isCreating)
                }

                if store.isSearchingUsers {
                    ProgressView()
                        .tint(ConfluoColors.primary)
                        .padding(.top, 24)
                    Spacer()
                } else {
                    List(store.userSearchResults) { hit in
                        Button {
                            startDM(with: hit.userId)
                        } label: {
                            HStack(spacing: 12) {
                                ConfluoAvatarView(
                                    displayName: hit.displayName ?? hit.userId,
                                    network: nil,
                                    size: 40,
                                    showNetworkBadge: false
                                )
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(hit.displayName ?? hit.userId)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(ConfluoColors.textPrimary)
                                    Text(hit.userId)
                                        .font(.caption)
                                        .foregroundStyle(ConfluoColors.textSecondary)
                                }
                                Spacer()
                            }
                        }
                        .buttonStyle(.plain)
                        .listRowBackground(ConfluoColors.background)
                    }
                    .listStyle(.plain)
                    .scrollContentBackground(.hidden)
                }
            }
            .background(ConfluoColors.background)
            .navigationTitle("Nuova chat")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Chiudi") { dismiss() }
                }
            }
        }
        .preferredColorScheme(.dark)
        .frame(minWidth: 360, minHeight: 420)
    }

    private func startDM(with userId: String) {
        guard !isCreating else { return }
        isCreating = true
        Task {
            defer { isCreating = false }
            if let roomId = await store.startDirectChat(with: userId) {
                onCreated(roomId)
            }
        }
    }
}

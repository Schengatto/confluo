import ConfluoCore
import SwiftUI

/// Categorized bridge directory allowing quick setup via bridge bot chats or in-app marketplace WebViews.
public struct BridgesHubView: View {
    @Bindable var store: ConfluoStore
    let onOpenBotRoom: (ChatRoomSummary) -> Void

    @State private var selectedCategory: BridgeCategory? = nil
    @State private var webLoginNetwork: BridgeNetwork?

    private let displayCategories: [BridgeCategory] = [.messaging, .social, .marketplace, .ai]

    public init(store: ConfluoStore, onOpenBotRoom: @escaping (ChatRoomSummary) -> Void) {
        self.store = store
        self.onOpenBotRoom = onOpenBotRoom
    }

    private var groupedStatuses: [(BridgeCategory, [BridgeStatus])] {
        let statuses = store.bridgeStatuses
        let categories = selectedCategory.map { [$0] } ?? displayCategories
        return categories.compactMap { category in
            let items = statuses.filter { $0.network.category == category }
            return items.isEmpty ? nil : (category, items)
        }
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                headerBanner

                // Category filter chips
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        categoryChip(title: "Tutti", isSelected: selectedCategory == nil) {
                            selectedCategory = nil
                        }
                        ForEach(displayCategories) { cat in
                            categoryChip(title: cat.label, isSelected: selectedCategory == cat) {
                                selectedCategory = (selectedCategory == cat) ? nil : cat
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                }

                // Categorized grids
                ForEach(groupedStatuses, id: \.0) { category, statuses in
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(spacing: 8) {
                            Image(systemName: category.symbolName)
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(ConfluoColors.primaryBright)
                            Text(category.label)
                                .font(.title3.weight(.bold))
                                .foregroundStyle(ConfluoColors.textPrimary)
                            Spacer()
                            Text("\(statuses.filter(\.isConnected).count)/\(statuses.count)")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(ConfluoColors.textSecondary)
                        }
                        .padding(.horizontal, 16)

                        LazyVGrid(
                            columns: [GridItem(.adaptive(minimum: 250), spacing: 12)],
                            spacing: 12
                        ) {
                            ForEach(statuses) { status in
                                BridgeCardView(
                                    status: status,
                                    onOpenBot: {
                                        Task {
                                            if let roomId = await store.openBridgeBotChat(for: status.network),
                                               let room = store.rooms.first(where: { $0.id == roomId }) {
                                                onOpenBotRoom(room)
                                            }
                                        }
                                    },
                                    onOpenWebLogin: status.network.webLoginURL != nil ? {
                                        webLoginNetwork = status.network
                                    } : nil
                                )
                            }
                        }
                        .padding(.horizontal, 16)
                    }
                }
            }
            .padding(.vertical, 16)
        }
        .background(ConfluoColors.background)
        .sheet(item: $webLoginNetwork) { network in
            if let url = network.webLoginURL {
                BridgeWebViewSheet(network: network, initialURL: url)
            }
        }
    }

    private var headerBanner: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Hub Bridge")
                .font(.system(size: 26, weight: .bold, design: .rounded))
                .foregroundStyle(ConfluoColors.textPrimary)
            Text("Collega WhatsApp, Telegram, Instagram, marketplace e assistenti AI direttamente dal tuo homeserver Matrix.")
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.textSecondary)
        }
        .padding(.horizontal, 16)
    }

    private func categoryChip(title: String, isSelected: Bool, action: @escaping () -> Void) -> some View {
        Button {
            withAnimation(.easeInOut(duration: 0.18)) { action() }
        } label: {
            Text(title)
                .font(.caption.weight(.semibold))
                .foregroundStyle(isSelected ? .white : ConfluoColors.textSecondary)
                .padding(.horizontal, 13)
                .padding(.vertical, 7)
                .background(
                    Capsule(style: .continuous)
                        .fill(isSelected ? ConfluoColors.primary : ConfluoColors.surfaceElevated)
                        .overlay(
                            Capsule(style: .continuous)
                                .strokeBorder(isSelected ? ConfluoColors.primaryBright : ConfluoColors.divider, lineWidth: 1)
                        )
                )
        }
        .buttonStyle(.plain)
    }
}

private struct BridgeCardView: View {
    let status: BridgeStatus
    let onOpenBot: () -> Void
    let onOpenWebLogin: (() -> Void)?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                NetworkBadgeView(network: status.network, style: .compactCircle(size: 38))

                VStack(alignment: .leading, spacing: 2) {
                    Text(status.network.displayName)
                        .font(.headline.weight(.semibold))
                        .foregroundStyle(ConfluoColors.textPrimary)
                    Text(status.summary)
                        .font(.caption)
                        .foregroundStyle(ConfluoColors.textSecondary)
                        .lineLimit(1)
                }

                Spacer()

                statusPill
            }

            HStack(spacing: 8) {
                Button(action: onOpenBot) {
                    Label(status.isConnected ? "Apri bot" : "Configura", systemImage: "terminal.fill")
                        .font(.caption.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 8)
                        .foregroundStyle(.white)
                        .background(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .fill(status.isConnected ? ConfluoColors.surfaceElevated : ConfluoColors.primary)
                        )
                }
                .buttonStyle(.plain)

                if let onOpenWebLogin {
                    Button(action: onOpenWebLogin) {
                        Label("Web Login", systemImage: "globe")
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .foregroundStyle(ConfluoColors.primaryBright)
                            .background(
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .fill(ConfluoColors.primaryContainer.opacity(0.85))
                            )
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .padding(14)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(ConfluoColors.surface)
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(
                            status.isConnected ? status.network.badgeColor.opacity(0.35) : ConfluoColors.divider,
                            lineWidth: 1
                        )
                )
        )
    }

    private var statusPill: some View {
        Text(status.isConnected ? "Connesso" : "Configura")
            .font(.caption2.weight(.bold))
            .foregroundStyle(status.isConnected ? ConfluoColors.success : ConfluoColors.textSecondary)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(
                Capsule(style: .continuous)
                    .fill(status.isConnected ? ConfluoColors.success.opacity(0.14) : ConfluoColors.surfaceElevated)
            )
    }
}

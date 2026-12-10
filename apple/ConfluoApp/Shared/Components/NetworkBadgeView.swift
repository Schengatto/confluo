import ConfluoCore
import SwiftUI

/// Crisp network badge rendered either as a compact circular corner badge or a titled pill.
public struct NetworkBadgeView: View {
    public enum Style {
        case compactCircle(size: CGFloat = 20)
        case pill
    }

    let network: BridgeNetwork
    let style: Style

    public init(network: BridgeNetwork, style: Style = .compactCircle()) {
        self.network = network
        self.style = style
    }

    public var body: some View {
        switch style {
        case .compactCircle(let size):
            ZStack {
                Circle()
                    .fill(network.badgeColor)
                    .shadow(color: network.badgeColor.opacity(0.45), radius: 3, y: 1)
                Text(network.shortLabel)
                    .font(.system(size: max(7, size * 0.40), weight: .heavy, design: .rounded))
                    .foregroundStyle(.white)
                    .minimumScaleFactor(0.6)
                    .lineLimit(1)
            }
            .frame(width: size, height: size)
            .overlay(
                Circle()
                    .strokeBorder(ConfluoColors.background, lineWidth: 2)
            )

        case .pill:
            HStack(spacing: 5) {
                Circle()
                    .fill(network.badgeColor)
                    .frame(width: 8, height: 8)
                    .shadow(color: network.badgeColor.opacity(0.6), radius: 3)
                Text(network.displayName)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(ConfluoColors.textPrimary)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(
                Capsule(style: .continuous)
                    .fill(network.badgeColor.opacity(0.16))
                    .overlay(
                        Capsule(style: .continuous)
                            .strokeBorder(network.badgeColor.opacity(0.38), lineWidth: 1)
                    )
            )
        }
    }
}

/// Circular room/user avatar with gradient initials fallback and optional corner network badge.
public struct ConfluoAvatarView: View {
    let displayName: String
    let network: BridgeNetwork?
    let avatarURL: URL?
    let size: CGFloat
    let showNetworkBadge: Bool

    public init(
        displayName: String,
        network: BridgeNetwork? = nil,
        avatarURL: URL? = nil,
        size: CGFloat = 50,
        showNetworkBadge: Bool = true
    ) {
        self.displayName = displayName
        self.network = network
        self.avatarURL = avatarURL
        self.size = size
        self.showNetworkBadge = showNetworkBadge
    }

    private var initials: String {
        let words = displayName
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .split(separator: " ")
        if words.count >= 2 {
            return String(words[0].prefix(1) + words[1].prefix(1)).uppercased()
        }
        return String(displayName.prefix(2)).uppercased()
    }

    private var accentColor: Color {
        network?.badgeColor ?? ConfluoColors.primary
    }

    public var body: some View {
        ZStack(alignment: .bottomTrailing) {
            Group {
                if let avatarURL {
                    AsyncImage(url: avatarURL) { phase in
                        switch phase {
                        case .success(let image):
                            image
                                .resizable()
                                .scaledToFill()
                        default:
                            initialsAvatar
                        }
                    }
                } else {
                    initialsAvatar
                }
            }
            .frame(width: size, height: size)
            .clipShape(Circle())
            .overlay(
                Circle()
                    .strokeBorder(Color.white.opacity(0.08), lineWidth: 1)
            )

            if showNetworkBadge, let network {
                NetworkBadgeView(
                    network: network,
                    style: .compactCircle(size: max(18, size * 0.40))
                )
                .offset(x: 3, y: 3)
            }
        }
        .frame(width: size, height: size)
    }

    private var initialsAvatar: some View {
        ZStack {
            LinearGradient(
                colors: [
                    accentColor.opacity(0.82),
                    ConfluoColors.surfaceElevated,
                ],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
            Text(initials.isEmpty ? "?" : initials)
                .font(.system(size: size * 0.36, weight: .bold, design: .rounded))
                .foregroundStyle(.white)
        }
    }
}

/// Compact live sync indicator pill.
public struct SyncStatusPill: View {
    let status: SyncStatus

    public init(status: SyncStatus) {
        self.status = status
    }

    private var dotColor: Color {
        switch status {
        case .running: return ConfluoColors.success
        case .connecting: return ConfluoColors.primaryBright
        case .offline: return ConfluoColors.warning
        case .error: return ConfluoColors.error
        case .disconnected: return ConfluoColors.textSecondary
        }
    }

    public var body: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(dotColor)
                .frame(width: 7, height: 7)
                .shadow(color: dotColor.opacity(0.75), radius: 3)
            Text(status.label)
                .font(.caption2.weight(.semibold))
                .foregroundStyle(ConfluoColors.textSecondary)
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(
            Capsule(style: .continuous)
                .fill(ConfluoColors.surfaceElevated)
                .overlay(
                    Capsule(style: .continuous)
                        .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                )
        )
    }
}

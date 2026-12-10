import ConfluoCore
import SwiftUI

public extension Color {
    init(hex: UInt32, alpha: Double = 1.0) {
        let r = Double((hex >> 16) & 0xFF) / 255.0
        let g = Double((hex >> 8) & 0xFF) / 255.0
        let b = Double(hex & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: alpha)
    }
}

public enum ConfluoColors {
    public static let background = Color(hex: 0x0E1015)
    public static let surface = Color(hex: 0x161922)
    public static let surfaceElevated = Color(hex: 0x1F2430)
    public static let primary = Color(hex: 0x7B61FF)
    public static let primaryBright = Color(hex: 0x9B86FF)
    public static let primaryDeep = Color(hex: 0x5E43E6)
    public static let primaryContainer = Color(hex: 0x2D2554)
    public static let textPrimary = Color(hex: 0xF3F4F6)
    public static let textSecondary = Color(hex: 0x9CA3AF)
    public static let divider = Color(hex: 0x262B38)
    public static let success = Color(hex: 0x22C55E)
    public static let warning = Color(hex: 0xF59E0B)
    public static let error = Color(hex: 0xEF4444)
}

public enum ConfluoGradients {
    public static let violetAccent = LinearGradient(
        colors: [ConfluoColors.primaryBright, ConfluoColors.primary, ConfluoColors.primaryDeep],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static let ownBubble = LinearGradient(
        colors: [Color(hex: 0x836BFF), Color(hex: 0x674CE8)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static let heroGlow = RadialGradient(
        colors: [
            ConfluoColors.primary.opacity(0.32),
            ConfluoColors.primaryContainer.opacity(0.16),
            Color.clear,
        ],
        center: .top,
        startRadius: 20,
        endRadius: 340
    )

    public static let cardHighlight = LinearGradient(
        colors: [
            Color.white.opacity(0.06),
            Color.white.opacity(0.01),
        ],
        startPoint: .top,
        endPoint: .bottom
    )
}

public extension BridgeNetwork {
    var badgeColor: Color {
        Color(hex: badgeColorHex)
    }
}

public enum ConfluoDateFormatter {
    private static let timeFormatter: DateFormatter = {
        let df = DateFormatter()
        df.locale = Locale(identifier: "it_IT")
        df.dateFormat = "HH:mm"
        return df
    }()

    private static let weekdayFormatter: DateFormatter = {
        let df = DateFormatter()
        df.locale = Locale(identifier: "it_IT")
        df.dateFormat = "EEE"
        return df
    }()

    private static let shortDateFormatter: DateFormatter = {
        let df = DateFormatter()
        df.locale = Locale(identifier: "it_IT")
        df.dateFormat = "d MMM"
        return df
    }()

    public static func relativeRoomTime(ms: Int64) -> String {
        guard ms > 0 else { return "" }
        let date = Date(timeIntervalSince1970: TimeInterval(ms) / 1000.0)
        let calendar = Calendar.current
        if calendar.isDateInToday(date) {
            return timeFormatter.string(from: date)
        }
        if calendar.isDateInYesterday(date) {
            return "Ieri"
        }
        if let days = calendar.dateComponents([.day], from: date, to: Date()).day, days < 7 {
            return weekdayFormatter.string(from: date).capitalized
        }
        return shortDateFormatter.string(from: date)
    }

    public static func messageTime(ms: Int64) -> String {
        guard ms > 0 else { return "" }
        let date = Date(timeIntervalSince1970: TimeInterval(ms) / 1000.0)
        return timeFormatter.string(from: date)
    }
}

public struct ConfluoErrorBanner: View {
    let message: String
    let onDismiss: () -> Void

    public init(message: String, onDismiss: @escaping () -> Void) {
        self.message = message
        self.onDismiss = onDismiss
    }

    public var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(ConfluoColors.error)
                .font(.subheadline)
            Text(message)
                .font(.footnote.weight(.medium))
                .foregroundStyle(ConfluoColors.textPrimary)
                .lineLimit(3)
            Spacer(minLength: 4)
            Button(action: onDismiss) {
                Image(systemName: "xmark")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .padding(6)
                    .background(Color.white.opacity(0.06), in: Circle())
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(ConfluoColors.surfaceElevated)
                .overlay(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .strokeBorder(ConfluoColors.error.opacity(0.45), lineWidth: 1)
                )
        )
        .shadow(color: .black.opacity(0.35), radius: 12, y: 4)
    }
}

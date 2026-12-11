import ConfluoCore
import SwiftUI
#if canImport(UIKit)
import UIKit
#elseif canImport(AppKit)
import AppKit
#endif

public extension Color {
    init(hex: UInt32, alpha: Double = 1.0) {
        let r = Double((hex >> 16) & 0xFF) / 255.0
        let g = Double((hex >> 8) & 0xFF) / 255.0
        let b = Double(hex & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: alpha)
    }

    static func dynamic(light: UInt32, dark: UInt32) -> Color {
        #if canImport(UIKit)
        return Color(
            UIColor { traits in
                let hex = traits.userInterfaceStyle == .dark ? dark : light
                return UIColor(
                    red: CGFloat((hex >> 16) & 0xFF) / 255.0,
                    green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                    blue: CGFloat(hex & 0xFF) / 255.0,
                    alpha: 1.0
                )
            }
        )
        #elseif canImport(AppKit)
        return Color(
            NSColor(name: nil) { appearance in
                let isDark = appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
                let hex = isDark ? dark : light
                return NSColor(
                    srgbRed: CGFloat((hex >> 16) & 0xFF) / 255.0,
                    green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                    blue: CGFloat(hex & 0xFF) / 255.0,
                    alpha: 1.0
                )
            }
        )
        #else
        return Color(hex: dark)
        #endif
    }
}

public extension ThemeMode {
    var preferredColorScheme: ColorScheme? {
        switch self {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }
}

public enum ConfluoColors {
    public static let background = Color.dynamic(light: 0xF6F7FB, dark: 0x0E1015)
    public static let surface = Color.dynamic(light: 0xFFFFFF, dark: 0x161922)
    public static let surfaceElevated = Color.dynamic(light: 0xECEFF6, dark: 0x1F2430)
    public static let primary = Color.dynamic(light: 0x684CE8, dark: 0x7B61FF)
    public static let primaryBright = Color.dynamic(light: 0x5638D6, dark: 0x9B86FF)
    public static let primaryDeep = Color.dynamic(light: 0x4E33C7, dark: 0x5E43E6)
    public static let primaryContainer = Color.dynamic(light: 0xE7E2FF, dark: 0x2D2554)
    public static let textPrimary = Color.dynamic(light: 0x111827, dark: 0xF3F4F6)
    public static let textSecondary = Color.dynamic(light: 0x525A6A, dark: 0x9CA3AF)
    public static let divider = Color.dynamic(light: 0xDDE2EC, dark: 0x262B38)
    public static let success = Color.dynamic(light: 0x16A34A, dark: 0x22C55E)
    public static let warning = Color.dynamic(light: 0xD97706, dark: 0xF59E0B)
    public static let error = Color.dynamic(light: 0xDC2626, dark: 0xEF4444)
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

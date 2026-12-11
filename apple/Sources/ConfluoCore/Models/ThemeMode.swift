import Foundation

/// User-configurable appearance preference shared by iOS and macOS clients.
public enum ThemeMode: String, CaseIterable, Codable, Identifiable, Sendable {
    case system
    case light
    case dark

    public static let userDefaultsKey = "confluo.themeMode"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .system: return "Sistema"
        case .light: return "Chiaro"
        case .dark: return "Scuro"
        }
    }

    public static func from(rawValue: String?) -> ThemeMode {
        guard let rawValue, let mode = ThemeMode(rawValue: rawValue) else {
            return .system
        }
        return mode
    }
}

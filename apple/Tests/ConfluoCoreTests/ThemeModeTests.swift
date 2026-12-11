import XCTest
@testable import ConfluoCore

final class ThemeModeTests: XCTestCase {
    func testDefaultFallbackIsSystem() {
        XCTAssertEqual(ThemeMode.from(rawValue: nil), .system)
        XCTAssertEqual(ThemeMode.from(rawValue: "unknown"), .system)
        XCTAssertEqual(ThemeMode.from(rawValue: "light"), .light)
        XCTAssertEqual(ThemeMode.from(rawValue: "dark"), .dark)
    }

    func testDisplayNamesAndOrder() {
        XCTAssertEqual(ThemeMode.allCases, [.system, .light, .dark])
        XCTAssertEqual(ThemeMode.allCases.map(\.displayName), ["Sistema", "Chiaro", "Scuro"])
    }
}

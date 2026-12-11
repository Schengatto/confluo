# Confluo for iOS & macOS

Native SwiftUI applications for **iOS 17+** (iPhone & iPad) and **macOS 14+** (Apple Silicon & Intel) built on top of the shared **`ConfluoCore`** Swift Package.

## Architecture

- **`Package.swift` (`ConfluoCore`)**: Pure Foundation / Security / Observation Swift package shared by iOS and macOS:
  - `Models/BridgeNetwork.swift` & `Models/BridgeNetworkDetector.swift`: Full 29-network catalog (`BridgeCategory`, `BridgeNetwork`, brand colors, ghost/bot detection, WhatsApp Status room filtering).
  - `Security/WebViewHostPolicy.swift`: Strict label-boundary allow-list policy for marketplace login WebViews (`Subito.it`, `Vinted`, `eBay`, `Airbnb`, `Wallapop`).
  - `Security/KeychainStore.swift`: Native Apple Keychain persistence for `SessionCredentials`.
  - `Matrix/MatrixSessionProtocol.swift` & `Matrix/MatrixHTTPClient.swift`: Async/await Matrix Client-Server API v3 client with `.well-known` discovery, `/sync` long-polling, timeline pagination, replies, edits, reactions, redactions, media upload/download, tags, typing indicators, and user directory search. Structured behind a protocol so `matrix-rust-components-swift` (E2EE) can be dropped in without modifying UI code.
  - `ViewModel/ConfluoStore.swift`: `@MainActor @Observable` state store for rooms, filters, active timeline, drafts, bridges hub, and settings.
- **`ConfluoApp/Shared/`**: Shared obsidian-dark SwiftUI design system (`#0E1015` canvas, `#161922` surface, `#1F2430` elevated cards, `#7B61FF` electric violet accent) and screens (`LoginView`, `InboxListView`, `ChatView`, `BridgesHubView`, `BridgeWebViewSheet`, `SettingsView`).
- **`ConfluoApp/iOS/`**: Adaptive `TabView` (iPhone) / `NavigationSplitView` (iPad), local notifications, haptic feedback.
- **`ConfluoApp/macOS/`**: 3-pane `NavigationSplitView` with network rail, keyboard shortcuts (`⌘K`, `⌘N`, `⌘1–4`, `⌘,`), `MenuBarExtra`, Dock unread badge, `Settings` scene, and drag-and-drop file attachments.

## Requirements

- macOS 14+ with **Xcode 16+** (Swift 5.10+)
- [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`)

## Building & Testing

### 1. Run `ConfluoCore` unit tests

```bash
cd apple
swift test
```

### 2. Generate `Confluo.xcodeproj`

```bash
cd apple
xcodegen generate
open Confluo.xcodeproj
```

### 3. Build from the command line

**iOS Simulator:**

```bash
cd apple
xcodebuild -project Confluo.xcodeproj \
  -scheme ConfluoIOS \
  -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO \
  build
```

**macOS:**

```bash
cd apple
xcodebuild -project Confluo.xcodeproj \
  -scheme ConfluoMac \
  -sdk macosx \
  CODE_SIGNING_ALLOWED=NO \
  build
```

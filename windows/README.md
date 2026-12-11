# Confluo for Windows (WinUI 3 / .NET 8)

Native Windows desktop client for **Confluo**, built with **WinUI 3**, **Windows App SDK 1.6**, and **.NET 8** using the Confluo Obsidian Violet Fluent theme and Mica backdrop.

## Solution Structure

- `Confluo.Windows.sln` — Visual Studio / .NET solution
- `src/Confluo.Core` (`net8.0`) — Cross-platform core library:
  - All 29 `BridgeNetwork` definitions, `BridgeCategory`, and `BridgeNetworkDetector`
  - Strict `WebViewHostPolicy` allow-list for custom marketplace bridge WebViews
  - `IMatrixClient` abstraction and `MatrixHttpClient` (Matrix Client-Server API v3: `.well-known` discovery, login/logout, `/sync` long-polling, timeline pagination, replies, edits, redactions, reactions, media upload/download, typing, read receipts, tags, user search, DM creation)
  - `ConfluoViewModel` (`CommunityToolkit.Mvvm`)
- `src/Confluo.Windows` (`net8.0-windows10.0.19041.0`) — Native WinUI 3 desktop app:
  - Responsive 3-pane Fluent shell with Mica backdrop and custom title bar
  - Inbox with `Ctrl+K` search, segmented tabs (`Inbox`, `Non lette`, `Archivio`), network filter chips, right-click actions, and live user search for new chats
  - Chat pane with message bubbles, quoted replies, reactions, edits/deletions, file picker, and drag-and-drop attachments
  - Bridges hub with categorized cards, quick commands, and embedded `WebView2` login dialog enforcing `WebViewHostPolicy`
  - Secure credential storage via Windows DPAPI (`ProtectedData`) and native Windows App Notifications (`AppNotificationManager`)
- `tests/Confluo.Core.Tests` (`net8.0`, xUnit) — Unit tests for bridge detection, WebView host policy, Matrix URL normalization & `/sync` parsing, and `ConfluoViewModel` filtering/sorting.

## Prerequisites

- **Windows 10 (1809+) or Windows 11**
- **.NET 8 SDK** (`8.0.x`)
- **Windows App SDK 1.6** runtime (installed automatically when building or via NuGet)
- **WebView2 Runtime** (preinstalled on Windows 11 and modern Windows 10)

## Build & Test

Run core unit tests (works on Windows, Linux, or macOS with .NET 8 SDK):

```bash
dotnet test windows/tests/Confluo.Core.Tests/Confluo.Core.Tests.csproj
```

Build the WinUI 3 desktop application on Windows (`x64` or `ARM64`):

```powershell
dotnet build windows/src/Confluo.Windows/Confluo.Windows.csproj -c Release -p:Platform=x64
```

Run locally in Debug mode:

```powershell
dotnet run --project windows/src/Confluo.Windows/Confluo.Windows.csproj -p:Platform=x64
```

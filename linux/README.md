# Confluo for Linux

Native Linux desktop client for **Confluo** built in Rust with **GTK4**, **Libadwaita**, **WebKitGTK 6.0**, and **Linux Secret Service** (`oo7`).

## Features

- **Unified 3-Pane Desktop Interface**: Navigation rail, filterable inbox (Inbox / Non lette / Archivio + network chips + instant `Ctrl+K` search), and modern chat view with Obsidian Dark + Electric Violet theming.
- **29 Bridge Networks**: Full support for Mautrix messaging, social, marketplace, AI assistant bridges, and native Matrix rooms with automatic network & bridge bot room detection.
- **Full Matrix Client-Server Support**: `.well-known` discovery, long-polling `/sync`, timeline pagination, Markdown formatting, replies, edits, redactions, reactions, file attachments, read receipts, room pinning (`m.favourite`), archiving (`m.lowpriority`), and user directory search.
- **Secure Ephemeral Bridge WebViews**: Embedded WebKitGTK 6.0 login windows for marketplace bridges (Subito.it, Vinted, eBay, Airbnb, Wallapop) backed by `NetworkSession::new_ephemeral()`, strict HTTPS-only `WebViewHostPolicy` label-boundary host allowlisting, and popup blocking.
- **Linux Desktop Integration**:
  - Credentials & Matrix SSSS Recovery Key stored in the system keyring via Secret Service (`oo7`), with a `0600` XDG data fallback when no keyring daemon is active.
  - Native desktop notifications via `gio::Notification`.
  - XDG autostart management (`~/.config/autostart/it.farnararo.confluo.desktop`).

## Installation

Prebuilt Linux packages are published on [GitHub Releases](https://github.com/getconfluo/confluo/releases/latest):

- **Arch Linux / EndeavourOS / Manjaro**: `sudo pacman -U confluo-<version>-linux-x86_64.pkg.tar.zst`
- **Debian / Ubuntu / Linux Mint**: `sudo apt install ./confluo-<version>-linux-x86_64.deb`
- **Fedora / openSUSE**: `sudo dnf install ./confluo-<version>-linux-x86_64.rpm` (or `sudo zypper install ./confluo-<version>-linux-x86_64.rpm`)
- **Flatpak (all distros)**: `flatpak install --user confluo-<version>-linux-x86_64.flatpak`

Packaging manifests (`nfpm.yaml`, Arch `PKGBUILD`, Flatpak manifest, and AppStream metadata) live under [`packaging/`](packaging/).

## Prerequisites

Install development headers for GTK4, Libadwaita, WebKitGTK 6.0, and libsecret:

- **Fedora**: `sudo dnf install gtk4-devel libadwaita-devel webkitgtk6.0-devel libsecret-devel`
- **Ubuntu / Debian**: `sudo apt install libgtk-4-dev libadwaita-1-dev libwebkitgtk-6.0-dev libsecret-1-dev`
- **Arch Linux**: `sudo pacman -S gtk4 libadwaita webkitgtk-6.0 libsecret`

## Build & Test

```bash
cd linux
cargo test
cargo build --release
```

Run the client:

```bash
./target/release/confluo
```

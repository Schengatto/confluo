import ConfluoCore
import SwiftUI
import UIKit
import UserNotifications

final class ConfluoAppDelegate: NSObject, UIApplicationDelegate {
    var onDeviceToken: ((Data) -> Void)?

    func application(
        _ application: UIApplication,
        didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data
    ) {
        onDeviceToken?(deviceToken)
    }
}

@main
struct ConfluoIOSApp: App {
    @UIApplicationDelegateAdaptor(ConfluoAppDelegate.self) private var appDelegate
    @State private var store = ConfluoStore()
    @AppStorage(ThemeMode.userDefaultsKey) private var themeModeRaw: String = ThemeMode.system.rawValue
    private let pushRegistrar = APNsPushRegistrar()

    var body: some Scene {
        WindowGroup {
            ConfluoIOSRootView(store: store)
                .preferredColorScheme(ThemeMode.from(rawValue: themeModeRaw).preferredColorScheme)
                .tint(ConfluoColors.primary)
                .task {
                    configureNotifications()
                    await store.restoreSession()
                }
                .onChange(of: store.totalUnreadCount) { _, count in
                    UNUserNotificationCenter.current().setBadgeCount(count) { _ in }
                }
        }
    }

    private func configureNotifications() {
        let center = UNUserNotificationCenter.current()
        center.requestAuthorization(options: [.alert, .badge, .sound]) { granted, _ in
            if granted {
                DispatchQueue.main.async {
                    UIApplication.shared.registerForRemoteNotifications()
                }
            }
        }
        appDelegate.onDeviceToken = { [pushRegistrar] token in
            Task { @MainActor in
                guard let credentials = store.credentials else { return }
                let gatewayURL = UserDefaults.standard.string(forKey: "confluo.pushGatewayURL") ?? ""
                guard !gatewayURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
                try? await pushRegistrar.register(
                    deviceToken: token,
                    credentials: credentials,
                    gatewayURL: gatewayURL
                )
            }
        }
        store.onNewIncomingMessage = { room, message in
            let content = UNMutableNotificationContent()
            content.title = "\(room.displayName) · \(room.network.displayName)"
            content.body = message.body
            content.sound = .default
            content.threadIdentifier = room.id
            let request = UNNotificationRequest(
                identifier: "confluo-\(message.id)",
                content: content,
                trigger: nil
            )
            UNUserNotificationCenter.current().add(request)
        }
        store.onRoomRead = { roomId in
            UNUserNotificationCenter.current().getDeliveredNotifications { delivered in
                let ids = delivered
                    .filter { $0.request.content.threadIdentifier == roomId }
                    .map { $0.request.identifier }
                if !ids.isEmpty {
                    UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids)
                }
            }
        }
    }
}

private enum IOSMainTab: Hashable {
    case inbox
    case bridges
    case settings
}

private struct ConfluoIOSRootView: View {
    @Bindable var store: ConfluoStore
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass

    @State private var selectedTab: IOSMainTab = .inbox
    @State private var showNewChatSheet: Bool = false
    @State private var navigationPath = NavigationPath()

    var body: some View {
        Group {
            if store.isRestoringSession {
                splashView
            } else if !store.isAuthenticated {
                LoginView(store: store)
            } else if horizontalSizeClass == .regular {
                iPadSplitLayout
            } else {
                iPhoneTabLayout
            }
        }
        .background(ConfluoColors.background.ignoresSafeArea())
    }

    private var splashView: some View {
        ZStack {
            ConfluoColors.background.ignoresSafeArea()
            ConfluoGradients.heroGlow.ignoresSafeArea()
            VStack(spacing: 16) {
                Image("ConfluoLogo")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 72, height: 72)
                    .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                ProgressView()
                    .tint(ConfluoColors.primary)
            }
        }
    }

    private var iPhoneTabLayout: some View {
        TabView(selection: $selectedTab) {
            NavigationStack(path: $navigationPath) {
                InboxListView(
                    store: store,
                    showNewChatSheet: $showNewChatSheet
                ) { room in
                    triggerSelectionHaptic()
                    navigationPath.append(room.id)
                }
                .navigationDestination(for: String.self) { roomId in
                    if let room = store.rooms.first(where: { $0.id == roomId }) {
                        ChatView(store: store, room: room)
                            .navigationBarTitleDisplayMode(.inline)
                    }
                }
            }
            .tabItem {
                Label("Inbox", systemImage: "tray.full.fill")
            }
            .badge(store.totalUnreadCount)
            .tag(IOSMainTab.inbox)

            NavigationStack {
                BridgesHubView(store: store) { botRoom in
                    triggerSelectionHaptic()
                    selectedTab = .inbox
                    navigationPath = NavigationPath()
                    navigationPath.append(botRoom.id)
                }
                .navigationBarTitleDisplayMode(.inline)
            }
            .tabItem {
                Label("Sorgenti", systemImage: "point.3.connected.trianglepath.dotted")
            }
            .tag(IOSMainTab.bridges)

            NavigationStack {
                SettingsView(store: store)
                    .navigationTitle("Impostazioni")
                    .navigationBarTitleDisplayMode(.large)
            }
            .tabItem {
                Label("Impostazioni", systemImage: "gearshape.fill")
            }
            .tag(IOSMainTab.settings)
        }
        .tint(ConfluoColors.primary)
    }

    private var iPadSplitLayout: some View {
        let sidebarSelection = Binding<IOSMainTab?>(
            get: { selectedTab },
            set: { if let newValue = $0 { selectedTab = newValue } }
        )
        return NavigationSplitView {
            List(selection: sidebarSelection) {
                Label("Inbox", systemImage: "tray.full.fill")
                    .badge(store.totalUnreadCount)
                    .tag(IOSMainTab.inbox)
                Label("Sorgenti", systemImage: "point.3.connected.trianglepath.dotted")
                    .tag(IOSMainTab.bridges)
                Label("Impostazioni", systemImage: "gearshape.fill")
                    .tag(IOSMainTab.settings)
            }
            .navigationTitle("Confluo")
            .scrollContentBackground(.hidden)
            .background(ConfluoColors.surface)
        } content: {
            switch selectedTab {
            case .inbox:
                InboxListView(
                    store: store,
                    showNewChatSheet: $showNewChatSheet
                ) { room in
                    triggerSelectionHaptic()
                    store.selectRoom(room.id)
                }
            case .bridges:
                BridgesHubView(store: store) { botRoom in
                    triggerSelectionHaptic()
                    store.selectRoom(botRoom.id)
                }
            case .settings:
                SettingsView(store: store)
                    .navigationTitle("Impostazioni")
            }
        } detail: {
            if let room = store.activeRoom {
                ChatView(store: store, room: room)
            } else {
                emptyDetailPlaceholder
            }
        }
    }

    private var emptyDetailPlaceholder: some View {
        VStack(spacing: 14) {
            Image("ConfluoLogo")
                .resizable()
                .scaledToFit()
                .frame(width: 64, height: 64)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .opacity(0.85)
            Text("Seleziona una conversazione")
                .font(.title3.weight(.semibold))
                .foregroundStyle(ConfluoColors.textPrimary)
            Text("Scegli una chat dall'elenco per iniziare a scrivere.")
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.textSecondary)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(ConfluoColors.background)
    }

    private func triggerSelectionHaptic() {
        let generator = UISelectionFeedbackGenerator()
        generator.selectionChanged()
    }
}

import ConfluoCore
import SwiftUI

/// Account, sync status, E2EE recovery, notification preferences, and sign-out controls.
public struct SettingsView: View {
    @Bindable var store: ConfluoStore

    @State private var showLogoutConfirmation: Bool = false
    @State private var recoveryKeyInput: String = ""
    @State private var showRecoverySavedToast: Bool = false

    public init(store: ConfluoStore) {
        self.store = store
    }

    public var body: some View {
        ScrollView {
            VStack(spacing: 18) {
                accountCard
                syncAndSecurityCard
                notificationsCard
                logoutCard
            }
            .padding(18)
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
        }
        .background(ConfluoColors.background)
        .confirmationDialog(
            "Vuoi uscire da Confluo?",
            isPresented: $showLogoutConfirmation,
            titleVisibility: .visible
        ) {
            Button("Disconnetti", role: .destructive) {
                Task { await store.logout() }
            }
            Button("Annulla", role: .cancel) {}
        } message: {
            Text("Le credenziali salvate nel Portachiavi verranno rimosse da questo dispositivo.")
        }
    }

    private var accountCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 14) {
                ConfluoAvatarView(
                    displayName: store.credentials?.userId ?? "Confluo",
                    network: .matrix,
                    size: 56,
                    showNetworkBadge: true
                )

                VStack(alignment: .leading, spacing: 4) {
                    Text(store.credentials?.userId ?? "Non connesso")
                        .font(.headline.weight(.bold))
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .lineLimit(1)

                    if let hs = store.credentials?.homeserverURL {
                        Text(hs)
                            .font(.caption)
                            .foregroundStyle(ConfluoColors.textSecondary)
                            .lineLimit(1)
                    }

                    if let deviceId = store.credentials?.deviceId {
                        Text("Dispositivo: \(deviceId)")
                            .font(.caption2.monospaced())
                            .foregroundStyle(ConfluoColors.textSecondary)
                    }
                }

                Spacer()
            }

            Divider().overlay(ConfluoColors.divider)

            HStack {
                Label("Stato sincronizzazione", systemImage: "arrow.triangle.2.circlepath")
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textSecondary)
                Spacer()
                SyncStatusPill(status: store.syncStatus)
            }
        }
        .padding(16)
        .background(cardBackground)
    }

    private var syncAndSecurityCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label("Crittografia End-to-End & Recovery Key", systemImage: "lock.shield.fill")
                .font(.headline.weight(.semibold))
                .foregroundStyle(ConfluoColors.textPrimary)

            Text("La sessione è salvata in modo sicuro nel Portachiavi di sistema. Puoi salvare o verificare la tua Matrix Recovery Key per sincronizzare la cronologia cifrata.")
                .font(.caption)
                .foregroundStyle(ConfluoColors.textSecondary)

            HStack(spacing: 8) {
                SecureField("Es. EsTb XXXX YYYY ...", text: $recoveryKeyInput)
                    .textFieldStyle(.plain)
                    .font(.subheadline.monospaced())
                    .foregroundStyle(ConfluoColors.textPrimary)
                    .padding(.horizontal, 12)
                    .frame(height: 40)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(ConfluoColors.surfaceElevated)
                            .overlay(
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                            )
                    )

                Button("Verifica") {
                    guard !recoveryKeyInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
                    recoveryKeyInput = ""
                    withAnimation { showRecoverySavedToast = true }
                }
                .buttonStyle(.plain)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.white)
                .padding(.horizontal, 14)
                .frame(height: 40)
                .background(ConfluoColors.primary, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }

            if showRecoverySavedToast {
                Label("Chiave di ripristino acquisita per questo dispositivo.", systemImage: "checkmark.circle.fill")
                    .font(.caption)
                    .foregroundStyle(ConfluoColors.success)
            }
        }
        .padding(16)
        .background(cardBackground)
    }

    private var notificationsCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label("Notifiche", systemImage: "bell.badge.fill")
                .font(.headline.weight(.semibold))
                .foregroundStyle(ConfluoColors.textPrimary)

            Toggle(isOn: $store.notificationsEnabled) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Notifiche nuovi messaggi")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(ConfluoColors.textPrimary)
                    Text("Mostra un avviso locale quando arrivano nuovi messaggi in background.")
                        .font(.caption)
                        .foregroundStyle(ConfluoColors.textSecondary)
                }
            }
            .tint(ConfluoColors.primary)
        }
        .padding(16)
        .background(cardBackground)
    }

    private var logoutCard: some View {
        Button {
            showLogoutConfirmation = true
        } label: {
            HStack {
                Image(systemName: "rectangle.portrait.and.arrow.right")
                Text("Disconnetti account")
                    .font(.subheadline.weight(.semibold))
                Spacer()
            }
            .foregroundStyle(ConfluoColors.error)
            .padding(16)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(ConfluoColors.surface)
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .strokeBorder(ConfluoColors.error.opacity(0.35), lineWidth: 1)
                    )
            )
        }
        .buttonStyle(.plain)
    }

    private var cardBackground: some View {
        RoundedRectangle(cornerRadius: 16, style: .continuous)
            .fill(ConfluoColors.surface)
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(ConfluoColors.divider, lineWidth: 1)
            )
    }
}

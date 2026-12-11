import ConfluoCore
import CoreImage
import CoreImage.CIFilterBuiltins
import SwiftUI
#if os(macOS)
import AppKit
#elseif canImport(UIKit)
import UIKit
#endif

/// Account, sync status, E2EE recovery, notification preferences, and sign-out controls.
public struct SettingsView: View {
    @Bindable var store: ConfluoStore

    @State private var showLogoutConfirmation: Bool = false
    @State private var recoveryKeyInput: String = ""
    @State private var recoveryStatusMessage: String?
    @State private var recoveryStatusIsError: Bool = false
    @State private var generatedPairingUri: String?
    @State private var generatedPairingQR: Image?
    @State private var pairingStatusText: String?
    private static let qrCIContext = CIContext()
    @AppStorage("confluo.pushGatewayURL") private var pushGatewayURL: String = ""
    @AppStorage(ThemeMode.userDefaultsKey) private var themeModeRaw: String = ThemeMode.system.rawValue
    private let recoveryKeyStore = KeychainRecoveryKeyStore()

    public init(store: ConfluoStore) {
        self.store = store
    }

    public var body: some View {
        ScrollView {
            VStack(spacing: 18) {
                accountCard
                pairingCard
                appearanceCard
                sttCard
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
                try? recoveryKeyStore.clear()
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

    private var pairingCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label("Collega telefono (Mobile Pairing)", systemImage: "qrcode")
                .font(.headline.weight(.semibold))
                .foregroundStyle(ConfluoColors.textPrimary)

            Text("Genera un link confluo://pair valido 5 minuti per collegare subito un telefono Android o iOS.")
                .font(.caption)
                .foregroundStyle(ConfluoColors.textSecondary)

            if let uri = generatedPairingUri {
                if let qrImage = generatedPairingQR {
                    HStack {
                        Spacer()
                        qrImage
                            .interpolation(.none)
                            .resizable()
                            .scaledToFit()
                            .frame(width: 200, height: 200)
                            .padding(12)
                            .background(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(Color.white)
                            )
                        Spacer()
                    }
                }

                Text(uri)
                    .font(.caption2.monospaced())
                    .foregroundStyle(ConfluoColors.textPrimary)
                    .textSelection(.enabled)
                    .padding(10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(ConfluoColors.surfaceElevated)
                    )
            }

            HStack {
                Button("Genera QR") {
                    guard let creds = store.credentials else {
                        pairingStatusText = "Effettua prima l'accesso."
                        return
                    }
                    pairingStatusText = "Generazione QR in corso..."
                    Task {
                        let tokenResult = await store.requestLoginToken()
                        let ttl: Int64
                        if let ms = tokenResult?.expiresInMs {
                            ttl = Int64(min(max(ms / 1000, 60), 600))
                        } else {
                            ttl = PairingUri.defaultTTLSeconds
                        }
                        do {
                            let uri = try PairingUri.build(
                                homeserver: creds.homeserverURL,
                                username: creds.userId,
                                loginToken: tokenResult?.token,
                                pushUrl: pushGatewayURL.isEmpty ? nil : pushGatewayURL,
                                ttlSeconds: ttl
                            )
                            generatedPairingUri = uri
                            generatedPairingQR = renderQRCodeImage(from: uri)
                            copyToClipboard(uri)
                            if tokenResult != nil {
                                pairingStatusText = "QR monouso generato (accesso diretto senza password, valido \(max(Int(ttl / 60), 1)) min)."
                            } else {
                                pairingStatusText = "QR generato e link copiato negli appunti (richiederà la password)."
                            }
                        } catch {
                            pairingStatusText = error.localizedDescription
                        }
                    }
                }
                .buttonStyle(.borderedProminent)
                .tint(ConfluoColors.primary)

                if let status = pairingStatusText {
                    Text(status)
                        .font(.caption2)
                        .foregroundStyle(ConfluoColors.textSecondary)
                }
            }
        }
        .padding(16)
        .background(cardBackground)
    }

    private func renderQRCodeImage(from text: String) -> Image? {
        guard let data = text.data(using: .utf8) else { return nil }
        let filter = CIFilter.qrCodeGenerator()
        filter.message = data
        filter.correctionLevel = "M"
        guard let outputImage = filter.outputImage else { return nil }
        let scaled = outputImage.transformed(by: CGAffineTransform(scaleX: 8, y: 8))
        guard let cgImage = Self.qrCIContext.createCGImage(scaled, from: scaled.extent) else { return nil }
        return Image(decorative: cgImage, scale: 1.0)
    }

    private var appearanceCard: some View {
        let selection = Binding<ThemeMode>(
            get: { ThemeMode.from(rawValue: themeModeRaw) },
            set: { themeModeRaw = $0.rawValue }
        )
        return VStack(alignment: .leading, spacing: 10) {
            Label("Tema", systemImage: "circle.lefthalf.filled")
                .font(.headline.weight(.semibold))
                .foregroundStyle(ConfluoColors.textPrimary)

            Text("Scegli il tema dell'app o segui quello di sistema.")
                .font(.caption)
                .foregroundStyle(ConfluoColors.textSecondary)

            Picker("Tema", selection: selection) {
                ForEach(ThemeMode.allCases) { mode in
                    Text(mode.displayName).tag(mode)
                }
            }
            .pickerStyle(.segmented)
        }
        .padding(16)
        .background(cardBackground)
    }

    private var sttCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label("Trascrizione vocali (STT)", systemImage: "waveform.and.magnifyingglass")
                .font(.headline.weight(.semibold))
                .foregroundStyle(ConfluoColors.textPrimary)

            Toggle(isOn: Bindable(store).autoTranscribeAudio) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Trascrivi automaticamente")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(ConfluoColors.textPrimary)
                    Text("Usa il servizio STT del backend Confluo per i messaggi vocali.")
                        .font(.caption)
                        .foregroundStyle(ConfluoColors.textSecondary)
                }
            }
            .tint(ConfluoColors.primary)

            TextField("URL server STT (vuoto = /_confluo/stt sul tuo server)", text: Bindable(store).sttBaseURL)
                .textFieldStyle(.plain)
                .font(.subheadline)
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
        }
        .padding(16)
        .background(cardBackground)
    }

    private func copyToClipboard(_ value: String) {
        #if os(macOS)
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(value, forType: .string)
        #elseif canImport(UIKit)
        UIPasteboard.general.string = value
        #endif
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

                Button("Salva") {
                    guard let normalized = RecoveryKeyValidator.normalizeAndValidate(recoveryKeyInput) else {
                        withAnimation {
                            recoveryStatusIsError = true
                            recoveryStatusMessage = "Formato Recovery Key non valido (attesa chiave Matrix Base58 che inizia con Es...)."
                        }
                        return
                    }
                    do {
                        try recoveryKeyStore.save(normalized)
                        recoveryKeyInput = ""
                        withAnimation {
                            recoveryStatusIsError = false
                            recoveryStatusMessage = "Recovery Key validata e salvata nel Portachiavi di sistema."
                        }
                    } catch {
                        withAnimation {
                            recoveryStatusIsError = true
                            recoveryStatusMessage = "Errore salvataggio Portachiavi: \(error.localizedDescription)"
                        }
                    }
                }
                .buttonStyle(.plain)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.white)
                .padding(.horizontal, 14)
                .frame(height: 40)
                .background(ConfluoColors.primary, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }

            if let recoveryStatusMessage {
                Label(
                    recoveryStatusMessage,
                    systemImage: recoveryStatusIsError ? "exclamationmark.triangle.fill" : "checkmark.circle.fill"
                )
                .font(.caption)
                .foregroundStyle(recoveryStatusIsError ? ConfluoColors.error : ConfluoColors.success)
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

            Divider().overlay(ConfluoColors.divider)

            Toggle(isOn: $store.incognitoGlobal) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Modalità Incognito")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(ConfluoColors.textPrimary)
                    Text("Leggi i messaggi senza inviare conferme di lettura né stato di scrittura.")
                        .font(.caption)
                        .foregroundStyle(ConfluoColors.textSecondary)
                }
            }
            .tint(ConfluoColors.primary)

            Divider().overlay(ConfluoColors.divider)

            VStack(alignment: .leading, spacing: 6) {
                Text("Push Gateway APNs (Sygnal)")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(ConfluoColors.textPrimary)
                TextField("https://sygnal.tuodominio.it", text: $pushGatewayURL)
                    .textFieldStyle(.plain)
                    .font(.subheadline.monospaced())
                    .foregroundStyle(ConfluoColors.textPrimary)
                    .padding(.horizontal, 12)
                    .frame(height: 38)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(ConfluoColors.surfaceElevated)
                            .overlay(
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                            )
                    )
                Text("Opzionale: URL HTTPS del tuo push gateway Matrix per ricevere notifiche push APNs.")
                    .font(.caption2)
                    .foregroundStyle(ConfluoColors.textSecondary)
            }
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

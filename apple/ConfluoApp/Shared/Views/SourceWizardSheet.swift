import ConfluoCore
import SwiftUI
#if os(iOS)
import UIKit
#elseif os(macOS)
import AppKit
#endif

/// Guided, transparent source-connection sheet for macOS and iOS.
/// Hides all underlying Matrix/bridge/bot mechanics from the user.
public struct SourceWizardSheet: View {
    @Bindable var store: ConfluoStore
    let state: SourceWizardState

    private var currentState: SourceWizardState {
        store.sourceWizardState ?? state
    }

    @State private var inputText: String = ""
    @State private var selectedCountry: CountryDialPrefix = CountryDialPrefix.common[0]
    @State private var confirmDisconnect: Bool = false
    @State private var syncSent: Bool = false
    @State private var copiedCode: Bool = false
    @State private var webLoginURL: URL?

    private var preferQR: Bool {
        #if os(macOS)
        return true
        #else
        return false
        #endif
    }

    public init(store: ConfluoStore, state: SourceWizardState) {
        self.store = store
        self.state = state
    }

    public var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 18) {
                    headerView
                    stepBody
                }
                .padding(22)
            }
            .background(ConfluoColors.background)
            .navigationTitle(navigationTitle)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Chiudi") {
                        store.closeSourceWizard()
                    }
                }
            }
        }
        .sheet(item: Binding(
            get: { webLoginURL.map { WebLoginTarget(url: $0) } },
            set: { if $0 == nil { webLoginURL = nil } }
        )) { target in
            BridgeWebViewSheet(
                network: currentState.network,
                initialURL: target.url,
                onCapturedPayload: { payload in
                    webLoginURL = nil
                    Task { await store.sendSourceWizardCommand(payload) }
                }
            )
        }
        #if os(macOS)
        .frame(minWidth: 420, idealWidth: 440, minHeight: 340, idealHeight: 420)
        #endif
    }

    private var navigationTitle: String {
        switch currentState.step {
        case .manageConnected, .selectLogoutLogin:
            return "Gestisci \(currentState.network.displayName)"
        case .disconnectSuccess:
            return "\(currentState.network.displayName) scollegato"
        default:
            return "Collega \(currentState.network.displayName)"
        }
    }

    private var headerView: some View {
        HStack(spacing: 12) {
            NetworkBadgeView(network: currentState.network, style: .compactCircle(size: 42))
            VStack(alignment: .leading, spacing: 2) {
                Text(currentState.network.displayName)
                    .font(.title3.weight(.bold))
                    .foregroundStyle(ConfluoColors.textPrimary)
                Text(currentState.network.category.label)
                    .font(.caption)
                    .foregroundStyle(ConfluoColors.textSecondary)
            }
            Spacer()
        }
    }

    @ViewBuilder
    private var stepBody: some View {
        switch currentState.step {
        case .manageConnected:
            manageConnectedView
        case .selectLogoutLogin(let logins):
            selectLogoutView(logins: logins)
        case .choosingMethod:
            choosingMethodView
        case .connecting:
            loadingView(text: "Preparazione collegamento con \(currentState.network.displayName)...")
        case .waitingReply:
            loadingView(text: "Connessione con \(currentState.network.displayName) in corso...")
        case .showingQR(let data):
            qrView(data: data)
        case .prompt(let prompt):
            promptView(prompt)
        case .success(let accountLabel):
            successView(accountLabel: accountLabel)
        case .disconnectSuccess:
            disconnectSuccessView
        case .error(let message):
            errorView(message: message)
        }
    }

    @ViewBuilder
    private var manageConnectedView: some View {
        Text("\(state.network.displayName) è collegato e sincronizza le tue chat in Confluo.")
            .font(.subheadline)
            .foregroundStyle(ConfluoColors.textSecondary)
            .frame(maxWidth: .infinity, alignment: .leading)

        if !confirmDisconnect {
            VStack(spacing: 10) {
                Button {
                    syncSent = true
                    Task { await store.sendSourceBackgroundSync() }
                } label: {
                    Label(syncSent ? "Sincronizzazione avviata" : "Sincronizza chat", systemImage: "arrow.triangle.2.circlepath")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .buttonStyle(.bordered)
                .disabled(syncSent)

                Button {
                    store.switchSourceWizardToLink(preferQR: preferQR)
                } label: {
                    Text("Aggiungi o ricollega account")
                        .font(.subheadline.weight(.medium))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .buttonStyle(.bordered)

                Button(role: .destructive) {
                    confirmDisconnect = true
                } label: {
                    Label("Scollega account", systemImage: "link.badge.minus")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .buttonStyle(.borderedProminent)
                .tint(ConfluoColors.error)
            }
        } else {
            VStack(spacing: 12) {
                Text("Vuoi davvero scollegare \(state.network.displayName)? Non riceverai più nuovi messaggi finché non lo ricolleghi.")
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textPrimary)
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .fill(ConfluoColors.error.opacity(0.14))
                    )

                HStack(spacing: 10) {
                    Button("Annulla") {
                        confirmDisconnect = false
                    }
                    .buttonStyle(.bordered)
                    .frame(maxWidth: .infinity)

                    Button("Conferma", role: .destructive) {
                        Task { await store.sendSourceWizardCommand("logout") }
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(ConfluoColors.error)
                    .frame(maxWidth: .infinity)
                }
            }
        }
    }

    private func selectLogoutView(logins: [SourceLogoutEntry]) -> some View {
        VStack(spacing: 10) {
            Text("Seleziona l'account \(state.network.displayName) da scollegare:")
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)

            ForEach(logins) { entry in
                Button(role: .destructive) {
                    Task { await store.sendSourceWizardCommand("logout \(entry.id)") }
                } label: {
                    Text("Scollega \(entry.label)")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .buttonStyle(.borderedProminent)
                .tint(ConfluoColors.error)
            }
        }
    }

    @ViewBuilder
    private var choosingMethodView: some View {
        Text("Scegli come collegare il tuo account \(state.network.displayName):")
            .font(.subheadline)
            .foregroundStyle(ConfluoColors.textSecondary)
            .frame(maxWidth: .infinity, alignment: .leading)

        VStack(spacing: 10) {
            if SourceWizardParser.supportsQRAndPhone(state.network) {
                if preferQR {
                    primaryButton("Inquadra codice QR (Consigliato)", systemImage: "qrcode") {
                        Task { await store.sendSourceWizardCommand("login qr") }
                    }
                    secondaryButton("Collega con numero di telefono") {
                        Task { await store.sendSourceWizardCommand("login phone") }
                    }
                } else {
                    primaryButton("Collega con numero di telefono", systemImage: "phone.fill") {
                        Task { await store.sendSourceWizardCommand("login phone") }
                    }
                    secondaryButton("Hai un secondo dispositivo? Usa QR") {
                        Task { await store.sendSourceWizardCommand("login qr") }
                    }
                }
                if state.network == .telegram {
                    DisclosureGroup("Prerequisito sul server: api_id e api_hash Telegram") {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(
                                "Se il bridge Telegram non risponde, crea la tua app gratuita una sola volta:\n" +
                                "1. Apri my.telegram.org/apps nel browser.\n" +
                                "2. Accedi col tuo numero Telegram (es. +39...) e conferma col codice ricevuto in Telegram.\n" +
                                "3. Clicca \"API development tools\".\n" +
                                "4. Compila App title (es. Confluo), Short name (es. confluo), Platform: Desktop e premi \"Create application\" (se compare ERROR disattiva VPN/ad-blocker).\n" +
                                "5. Inserisci api_id e api_hash nel server (Docker o add-on Home Assistant) e riavvia il bridge."
                            )
                            .font(.caption)
                            .foregroundStyle(ConfluoColors.textSecondary)
                            Link("Apri my.telegram.org/apps", destination: URL(string: "https://my.telegram.org/apps")!)
                                .font(.caption.weight(.semibold))
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.top, 6)
                    }
                    .font(.caption.weight(.medium))
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .padding(10)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(ConfluoColors.surface)
                    )
                }
            } else if state.network == .instagram {
                primaryButton("Accedi con email e password", systemImage: "person.badge.key.fill") {
                    Task { await store.sendSourceWizardCommand("login android") }
                }
                secondaryButton("Altri metodi di accesso") {
                    Task { await store.sendSourceWizardCommand("login") }
                }
            } else {
                primaryButton("Collega \(state.network.displayName)", systemImage: "link") {
                    Task { await store.sendSourceWizardCommand("login") }
                }
            }
        }
    }

    private func loadingView(text: String) -> some View {
        VStack(spacing: 14) {
            ProgressView()
                .controlSize(.large)
                .tint(ConfluoColors.primary)
            Text(text)
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.textSecondary)
                .multilineTextAlignment(.center)
        }
        .padding(.vertical, 24)
    }

    @ViewBuilder
    private func qrView(data: Data) -> some View {
        if let qrImage = decodePlatformImage(from: data) {
            qrImage
                .interpolation(.none)
                .resizable()
                .scaledToFit()
                .frame(width: 220, height: 220)
                .padding(14)
                .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(.white))
        }

        Text("Apri \(state.network.displayName) sul telefono e inquadra questo codice QR.")
            .font(.subheadline)
            .foregroundStyle(ConfluoColors.textSecondary)
            .multilineTextAlignment(.center)

        HStack(spacing: 10) {
            Button("Nuovo QR") {
                Task { await store.sendSourceWizardCommand("login qr") }
            }
            .buttonStyle(.bordered)

            if SourceWizardParser.supportsQRAndPhone(state.network) {
                Button("Usa numero di telefono") {
                    Task { await store.sendSourceWizardCommand("login phone") }
                }
                .buttonStyle(.plain)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(ConfluoColors.primaryBright)
            }
        }
    }

    @ViewBuilder
    private func promptView(_ prompt: SourceWizardPrompt) -> some View {
        switch prompt {
        case .pairingCode(let code, let instruction):
            VStack(spacing: 12) {
                HStack {
                    Text(code)
                        .font(.system(size: 24, weight: .bold, design: .monospaced))
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .textSelection(.enabled)
                    Spacer()
                    Button {
                        copyToClipboard(code)
                        copiedCode = true
                    } label: {
                        Label(copiedCode ? "Copiato" : "Copia", systemImage: copiedCode ? "checkmark" : "doc.on.doc")
                            .font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                }
                .padding(14)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(ConfluoColors.primary.opacity(0.14))
                )

                Text(instruction)
                    .font(.caption)
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("In attesa di conferma da \(state.network.displayName)...")
                        .font(.caption)
                        .foregroundStyle(ConfluoColors.textSecondary)
                }
            }

        case .phoneInput(let instruction):
            VStack(spacing: 12) {
                Text(instruction)
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 8) {
                    Picker("Prefisso", selection: $selectedCountry) {
                        ForEach(CountryDialPrefix.common) { country in
                            Text("\(country.iso) \(country.dialCode)").tag(country)
                        }
                    }
                    .labelsHidden()
                    .frame(width: 110)

                    TextField("Numero di telefono", text: $inputText)
                        .textFieldStyle(.roundedBorder)
                        #if os(iOS)
                        .keyboardType(.phonePad)
                        #endif
                        .onSubmit { submitPhone() }
                }

                primaryButton("Continua", systemImage: "arrow.right") {
                    submitPhone()
                }
            }

        case .emailOrUsername(let instruction):
            singleInputView(instruction: instruction, placeholder: "Email o nome utente", buttonLabel: "Continua", isSecure: false)

        case .password(let instruction, let isTwoFactor):
            singleInputView(instruction: instruction, placeholder: isTwoFactor ? "Password 2FA" : "Password", buttonLabel: "Accedi", isSecure: true)

        case .verificationCode(let instruction, let fieldLabel):
            singleInputView(instruction: instruction, placeholder: fieldLabel, buttonLabel: "Verifica", isSecure: false)

        case .browserFallbackChoice:
            VStack(spacing: 10) {
                Text("Scegli come continuare l'accesso a \(state.network.displayName):")
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                primaryButton("Continua nel browser", systemImage: "globe") {
                    Task { await store.sendSourceWizardCommand("Continue in browser") }
                }
                secondaryButton("Riprova con email e password") {
                    Task { await store.sendSourceWizardCommand("Try email and password again") }
                }
            }

        case .messengerFlowChoice(let options):
            VStack(spacing: 10) {
                Text("Scegli il tipo di account con cui accedere:")
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                ForEach(options, id: \.self) { flow in
                    let label = flow.lowercased() == "facebook" ? "Facebook" : "Messenger"
                    primaryButton("Continua con \(label)", systemImage: "person.fill") {
                        Task { await store.sendSourceWizardCommand("login \(flow)") }
                    }
                }
            }

        case .webLogin(let authorizeURL, let preferMessengerDomain):
            let resolvedURL: URL? = authorizeURL
                ?? (state.network == .messenger && preferMessengerDomain ? URL(string: "https://www.messenger.com/login") : state.network.webLoginURL)
            VStack(spacing: 12) {
                Text("Accedi al tuo account \(state.network.displayName) nel browser integrato. Il collegamento si completerà automaticamente.")
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)

                if let url = resolvedURL {
                    primaryButton("Accedi a \(state.network.displayName)", systemImage: "globe") {
                        webLoginURL = url
                    }
                    .onAppear {
                        if webLoginURL == nil {
                            webLoginURL = url
                        }
                    }
                }
            }

        case .genericInput(let instruction, let fieldLabel):
            singleInputView(instruction: instruction, placeholder: fieldLabel, buttonLabel: "Continua", isSecure: false)
        }
    }

    private func singleInputView(
        instruction: String,
        placeholder: String,
        buttonLabel: String,
        isSecure: Bool
    ) -> some View {
        VStack(spacing: 12) {
            Text(instruction)
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)

            if isSecure {
                SecureField(placeholder, text: $inputText)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit { submitText() }
            } else {
                TextField(placeholder, text: $inputText)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit { submitText() }
            }

            primaryButton(buttonLabel, systemImage: "arrow.right") {
                submitText()
            }
        }
    }

    private func successView(accountLabel: String?) -> some View {
        VStack(spacing: 12) {
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 48))
                .foregroundStyle(ConfluoColors.success)
            Text("\(state.network.displayName) collegato!")
                .font(.title3.weight(.bold))
                .foregroundStyle(ConfluoColors.textPrimary)
            if let accountLabel {
                Text("Account: \(accountLabel)")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(ConfluoColors.textPrimary)
            }
            Text("Le tue chat appariranno nella Inbox nei prossimi istanti.")
                .font(.caption)
                .foregroundStyle(ConfluoColors.textSecondary)
                .multilineTextAlignment(.center)
            primaryButton("Fatto", systemImage: "checkmark") {
                store.closeSourceWizard()
            }
        }
    }

    private var disconnectSuccessView: some View {
        VStack(spacing: 12) {
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 48))
                .foregroundStyle(ConfluoColors.success)
            Text("\(state.network.displayName) scollegato!")
                .font(.title3.weight(.bold))
                .foregroundStyle(ConfluoColors.textPrimary)
            Text("Puoi ricollegare il tuo account in qualsiasi momento da questa schermata.")
                .font(.caption)
                .foregroundStyle(ConfluoColors.textSecondary)
                .multilineTextAlignment(.center)
            primaryButton("Fatto", systemImage: "checkmark") {
                store.closeSourceWizard()
            }
        }
    }

    private func errorView(message: String) -> some View {
        VStack(spacing: 14) {
            Text(message)
                .font(.subheadline)
                .foregroundStyle(ConfluoColors.error)
                .frame(maxWidth: .infinity, alignment: .leading)
            HStack(spacing: 10) {
                Button("Chiudi") {
                    store.closeSourceWizard()
                }
                .buttonStyle(.bordered)
                .frame(maxWidth: .infinity)

                Button("Riprova") {
                    store.retrySourceWizard(preferQR: preferQR)
                }
                .buttonStyle(.borderedProminent)
                .tint(ConfluoColors.primary)
                .frame(maxWidth: .infinity)
            }
        }
    }

    private func primaryButton(_ title: String, systemImage: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .font(.subheadline.weight(.semibold))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 10)
        }
        .buttonStyle(.borderedProminent)
        .tint(ConfluoColors.primary)
    }

    private func secondaryButton(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.subheadline.weight(.medium))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 8)
        }
        .buttonStyle(.bordered)
    }

    private func submitPhone() {
        let composed = SourceWizardParser.composePhoneNumber(dialCode: selectedCountry.dialCode, rawInput: inputText)
        guard !composed.isEmpty else { return }
        inputText = ""
        Task { await store.sendSourceWizardCommand(composed) }
    }

    private func submitText() {
        let trimmed = inputText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        inputText = ""
        Task { await store.sendSourceWizardCommand(trimmed) }
    }

    private func copyToClipboard(_ text: String) {
        #if os(iOS)
        UIPasteboard.general.string = text
        #elseif os(macOS)
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
        #endif
    }

    private func decodePlatformImage(from data: Data) -> Image? {
        #if os(iOS)
        guard let ui = UIImage(data: data) else { return nil }
        return Image(uiImage: ui)
        #elseif os(macOS)
        guard let ns = NSImage(data: data) else { return nil }
        return Image(nsImage: ns)
        #else
        return nil
        #endif
    }
}

private struct WebLoginTarget: Identifiable {
    let url: URL
    var id: String { url.absoluteString }
}

import ConfluoCore
import SwiftUI

/// Centered Confluo sign-in experience with ambient violet glow and homeserver auto-discovery.
public struct LoginView: View {
    @Bindable var store: ConfluoStore

    @State private var homeserver: String = ""
    @State private var username: String = ""
    @State private var password: String = ""
    @State private var showPassword: Bool = false

    public init(store: ConfluoStore) {
        self.store = store
    }

    private var canSubmit: Bool {
        !homeserver.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !password.isEmpty
            && !store.isLoggingIn
    }

    public var body: some View {
        ZStack {
            ConfluoColors.background
                .ignoresSafeArea()

            ConfluoGradients.heroGlow
                .ignoresSafeArea()

            ScrollView {
                VStack(spacing: 26) {
                    Spacer(minLength: 28)

                    // Brand Hero
                    VStack(spacing: 14) {
                        ZStack {
                            Circle()
                                .fill(ConfluoColors.primary.opacity(0.20))
                                .frame(width: 102, height: 102)
                                .blur(radius: 16)

                            Image("ConfluoLogo")
                                .resizable()
                                .scaledToFit()
                                .frame(width: 78, height: 78)
                                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                                        .strokeBorder(Color.white.opacity(0.14), lineWidth: 1)
                                )
                                .shadow(color: ConfluoColors.primary.opacity(0.45), radius: 18, y: 6)
                        }

                        VStack(spacing: 6) {
                            Text("Confluo")
                                .font(.system(size: 32, weight: .bold, design: .rounded))
                                .foregroundStyle(ConfluoColors.textPrimary)

                            Text("Tutte le tue chat, un'unica inbox su Matrix.")
                                .font(.subheadline)
                                .foregroundStyle(ConfluoColors.textSecondary)
                                .multilineTextAlignment(.center)
                        }
                    }

                    // Form Card
                    VStack(spacing: 16) {
                        fieldGroup(
                            title: "Homeserver",
                            systemImage: "server.rack",
                            placeholder: "es. matrix.tuodominio.it",
                            text: $homeserver,
                            isSecure: false,
                            isURL: true
                        )

                        fieldGroup(
                            title: "Nome utente",
                            systemImage: "person.fill",
                            placeholder: "utente o @utente:dominio",
                            text: $username,
                            isSecure: false,
                            isURL: false
                        )

                        fieldGroup(
                            title: "Password",
                            systemImage: "lock.fill",
                            placeholder: "La tua password Matrix",
                            text: $password,
                            isSecure: true,
                            isURL: false
                        )

                        if let error = store.errorMessage {
                            ConfluoErrorBanner(message: error) {
                                store.dismissError()
                            }
                            .transition(.move(edge: .top).combined(with: .opacity))
                        }

                        Button {
                            Task {
                                await store.login(
                                    homeserver: homeserver,
                                    username: username,
                                    password: password
                                )
                            }
                        } label: {
                            HStack(spacing: 10) {
                                if store.isLoggingIn {
                                    ProgressView()
                                        .controlSize(.small)
                                        .tint(.white)
                                }
                                Text(store.isLoggingIn ? "Accesso in corso..." : "Accedi a Confluo")
                                    .font(.headline.weight(.semibold))
                            }
                            .frame(maxWidth: .infinity)
                            .frame(height: 50)
                            .foregroundStyle(.white)
                            .background(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(ConfluoGradients.violetAccent)
                                    .opacity(canSubmit ? 1.0 : 0.45)
                            )
                            .shadow(
                                color: ConfluoColors.primary.opacity(canSubmit ? 0.42 : 0),
                                radius: 14,
                                y: 6
                            )
                        }
                        .buttonStyle(.plain)
                        .disabled(!canSubmit)
                        .padding(.top, 4)
                    }
                    .padding(22)
                    .background(
                        RoundedRectangle(cornerRadius: 22, style: .continuous)
                            .fill(ConfluoColors.surface)
                            .overlay(
                                RoundedRectangle(cornerRadius: 22, style: .continuous)
                                    .fill(ConfluoGradients.cardHighlight)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: 22, style: .continuous)
                                    .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                            )
                    )
                    .frame(maxWidth: 420)

                    // Network Preview Strip
                    HStack(spacing: 8) {
                        ForEach([BridgeNetwork.whatsapp, .telegram, .instagram, .signal, .slack, .discord], id: \.self) { net in
                            NetworkBadgeView(network: net, style: .compactCircle(size: 26))
                        }
                        Text("+23 reti")
                            .font(.caption.weight(.medium))
                            .foregroundStyle(ConfluoColors.textSecondary)
                            .padding(.leading, 4)
                    }
                    .padding(.top, 4)

                    Spacer(minLength: 24)
                }
                .padding(.horizontal, 20)
                .frame(maxWidth: .infinity)
            }
        }
        .preferredColorScheme(.dark)
        .animation(.spring(response: 0.32, dampingFraction: 0.85), value: store.errorMessage)
    }

    @ViewBuilder
    private func fieldGroup(
        title: String,
        systemImage: String,
        placeholder: String,
        text: Binding<String>,
        isSecure: Bool,
        isURL: Bool
    ) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(title)
                .font(.caption.weight(.semibold))
                .foregroundStyle(ConfluoColors.textSecondary)

            HStack(spacing: 10) {
                Image(systemName: systemImage)
                    .font(.subheadline)
                    .foregroundStyle(ConfluoColors.primaryBright)
                    .frame(width: 20)

                if isSecure && !showPassword {
                    SecureField(placeholder, text: text)
                        .textFieldStyle(.plain)
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .onSubmit {
                            if canSubmit {
                                Task {
                                    await store.login(
                                        homeserver: homeserver,
                                        username: username,
                                        password: password
                                    )
                                }
                            }
                        }
                } else {
                    TextField(placeholder, text: text)
                        .textFieldStyle(.plain)
                        .foregroundStyle(ConfluoColors.textPrimary)
                        .autocorrectionDisabled(true)
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        .keyboardType(isURL ? .URL : .default)
                        #endif
                }

                if isSecure {
                    Button {
                        showPassword.toggle()
                    } label: {
                        Image(systemName: showPassword ? "eye.slash.fill" : "eye.fill")
                            .font(.caption)
                            .foregroundStyle(ConfluoColors.textSecondary)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 14)
            .frame(height: 46)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(ConfluoColors.surfaceElevated)
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .strokeBorder(ConfluoColors.divider, lineWidth: 1)
                    )
            )
        }
    }
}

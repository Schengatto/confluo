import ConfluoCore
import SwiftUI
import WebKit

/// In-app marketplace bridge login sheet enforcing `WebViewHostPolicy` on every navigation.
public struct BridgeWebViewSheet: View {
    let network: BridgeNetwork
    let initialURL: URL
    let onCapturedPayload: ((String) -> Void)?

    @Environment(\.dismiss) private var dismiss
    @State private var blockedHostMessage: String?
    @State private var isLoading: Bool = true
    @State private var currentHost: String = ""

    public init(
        network: BridgeNetwork,
        initialURL: URL,
        onCapturedPayload: ((String) -> Void)? = nil
    ) {
        self.network = network
        self.initialURL = initialURL
        self.onCapturedPayload = onCapturedPayload
    }

    public var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if let blockedHostMessage {
                    ConfluoErrorBanner(message: blockedHostMessage) {
                        self.blockedHostMessage = nil
                    }
                    .padding(10)
                }

                ZStack {
                    PolicyEnforcedWebView(
                        network: network,
                        initialURL: initialURL,
                        isLoading: $isLoading,
                        currentHost: $currentHost,
                        blockedHostMessage: $blockedHostMessage,
                        onCapturedPayload: { payload in
                            onCapturedPayload?(payload)
                            dismiss()
                        }
                    )

                    if isLoading {
                        ProgressView()
                            .tint(ConfluoColors.primary)
                            .padding(14)
                            .background(.ultraThinMaterial, in: Circle())
                    }
                }
            }
            .background(ConfluoColors.background)
            .navigationTitle("Accesso \(network.displayName)")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Chiudi") { dismiss() }
                }
                if !currentHost.isEmpty {
                    ToolbarItem(placement: .automatic) {
                        Label(currentHost, systemImage: "lock.shield.fill")
                            .font(.caption)
                            .foregroundStyle(ConfluoColors.success)
                    }
                }
            }
        }
        .preferredColorScheme(.dark)
        #if os(macOS)
        .frame(minWidth: 460, minHeight: 620)
        #endif
    }
}

#if os(iOS)
private struct PolicyEnforcedWebView: UIViewRepresentable {
    let network: BridgeNetwork
    let initialURL: URL
    @Binding var isLoading: Bool
    @Binding var currentHost: String
    @Binding var blockedHostMessage: String?
    let onCapturedPayload: (String) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(parent: self)
    }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = context.coordinator
        webView.load(URLRequest(url: initialURL))
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let parent: PolicyEnforcedWebView
        private var didCapture = false

        init(parent: PolicyEnforcedWebView) {
            self.parent = parent
        }

        func webView(
            _ webView: WKWebView,
            decidePolicyFor navigationAction: WKNavigationAction,
            decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
        ) {
            guard let url = navigationAction.request.url else {
                decisionHandler(.cancel)
                return
            }
            if navigationAction.targetFrame?.isMainFrame == false {
                let scheme = url.scheme?.lowercased()
                let isSafeSubframe = scheme == "https" || url.absoluteString.lowercased() == "about:blank"
                decisionHandler(isSafeSubframe ? .allow : .cancel)
                return
            }
            if WebViewHostPolicy.isAllowedNavigation(url: url, for: parent.network) {
                parent.currentHost = url.host ?? ""
                decisionHandler(.allow)
            } else {
                parent.isLoading = false
                parent.blockedHostMessage = "Navigazione bloccata verso host non autorizzato: \(url.host ?? url.absoluteString)"
                decisionHandler(.cancel)
            }
        }

        func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
            parent.isLoading = true
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            parent.isLoading = false
            parent.currentHost = webView.url?.host ?? ""
            guard !didCapture, let url = webView.url else { return }
            let network = parent.network
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                guard let self, !self.didCapture else { return }
                var map: [String: String] = [:]
                for cookie in cookies where !cookie.name.isEmpty && !cookie.value.isEmpty {
                    map[cookie.name] = cookie.value
                }
                if let payload = Self.buildCapturedPayload(network: network, url: url, cookies: map) {
                    self.didCapture = true
                    DispatchQueue.main.async {
                        self.parent.onCapturedPayload(payload)
                    }
                }
            }
        }

        private static func buildCapturedPayload(
            network: BridgeNetwork,
            url: URL,
            cookies: [String: String]
        ) -> String? {
            let lower = url.absoluteString.lowercased()
            switch network {
            case .linkedin:
                guard !lower.contains("/login"), !lower.contains("/checkpoint"),
                      let liAt = cookies["li_at"], let jsession = cookies["JSESSIONID"],
                      let data = try? JSONSerialization.data(withJSONObject: ["li_at": liAt, "JSESSIONID": jsession]),
                      let json = String(data: data, encoding: .utf8) else { return nil }
                return json
            case .messenger:
                guard !lower.contains("/login"), !lower.contains("/checkpoint"),
                      cookies["c_user"] != nil, cookies["xs"] != nil,
                      let data = try? JSONSerialization.data(withJSONObject: cookies),
                      let json = String(data: data, encoding: .utf8) else { return nil }
                return json
            case .vinted:
                guard !lower.contains("/login"), !lower.contains("/member/signup"),
                      cookies["access_token_web"] != nil || cookies["_vinted_fr_session"] != nil,
                      let data = try? JSONSerialization.data(withJSONObject: cookies),
                      let json = String(data: data, encoding: .utf8) else { return nil }
                return "login \(json)"
            case .airbnb:
                guard !lower.contains("/login"),
                      cookies["_aat"] != nil,
                      let data = try? JSONSerialization.data(withJSONObject: cookies),
                      let json = String(data: data, encoding: .utf8) else { return nil }
                return "login \(json)"
            default:
                return nil
            }
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            parent.isLoading = false
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            parent.isLoading = false
        }
    }
}
#elseif os(macOS)
private struct PolicyEnforcedWebView: NSViewRepresentable {
    let network: BridgeNetwork
    let initialURL: URL
    @Binding var isLoading: Bool
    @Binding var currentHost: String
    @Binding var blockedHostMessage: String?
    let onCapturedPayload: (String) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(parent: self)
    }

    func makeNSView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = context.coordinator
        webView.load(URLRequest(url: initialURL))
        return webView
    }

    func updateNSView(_ nsView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let parent: PolicyEnforcedWebView
        private var didCapture = false

        init(parent: PolicyEnforcedWebView) {
            self.parent = parent
        }

        func webView(
            _ webView: WKWebView,
            decidePolicyFor navigationAction: WKNavigationAction,
            decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
        ) {
            guard let url = navigationAction.request.url else {
                decisionHandler(.cancel)
                return
            }
            if navigationAction.targetFrame?.isMainFrame == false {
                let scheme = url.scheme?.lowercased()
                let isSafeSubframe = scheme == "https" || url.absoluteString.lowercased() == "about:blank"
                decisionHandler(isSafeSubframe ? .allow : .cancel)
                return
            }
            if WebViewHostPolicy.isAllowedNavigation(url: url, for: parent.network) {
                parent.currentHost = url.host ?? ""
                decisionHandler(.allow)
            } else {
                parent.isLoading = false
                parent.blockedHostMessage = "Navigazione bloccata verso host non autorizzato: \(url.host ?? url.absoluteString)"
                decisionHandler(.cancel)
            }
        }

        func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
            parent.isLoading = true
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            parent.isLoading = false
            parent.currentHost = webView.url?.host ?? ""
            guard !didCapture, let url = webView.url else { return }
            let network = parent.network
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                guard let self, !self.didCapture else { return }
                var map: [String: String] = [:]
                for cookie in cookies where !cookie.name.isEmpty && !cookie.value.isEmpty {
                    map[cookie.name] = cookie.value
                }
                if let payload = Self.buildCapturedPayload(network: network, url: url, cookies: map) {
                    self.didCapture = true
                    DispatchQueue.main.async {
                        self.parent.onCapturedPayload(payload)
                    }
                }
            }
        }

        private static func buildCapturedPayload(
            network: BridgeNetwork,
            url: URL,
            cookies: [String: String]
        ) -> String? {
            let lower = url.absoluteString.lowercased()
            switch network {
            case .linkedin:
                guard !lower.contains("/login"), !lower.contains("/checkpoint"),
                      let liAt = cookies["li_at"], let jsession = cookies["JSESSIONID"],
                      let data = try? JSONSerialization.data(withJSONObject: ["li_at": liAt, "JSESSIONID": jsession]),
                      let json = String(data: data, encoding: .utf8) else { return nil }
                return json
            case .messenger:
                guard !lower.contains("/login"), !lower.contains("/checkpoint"),
                      cookies["c_user"] != nil, cookies["xs"] != nil,
                      let data = try? JSONSerialization.data(withJSONObject: cookies),
                      let json = String(data: data, encoding: .utf8) else { return nil }
                return json
            case .vinted:
                guard !lower.contains("/login"), !lower.contains("/member/signup"),
                      cookies["access_token_web"] != nil || cookies["_vinted_fr_session"] != nil,
                      let data = try? JSONSerialization.data(withJSONObject: cookies),
                      let json = String(data: data, encoding: .utf8) else { return nil }
                return "login \(json)"
            case .airbnb:
                guard !lower.contains("/login"),
                      cookies["_aat"] != nil,
                      let data = try? JSONSerialization.data(withJSONObject: cookies),
                      let json = String(data: data, encoding: .utf8) else { return nil }
                return "login \(json)"
            default:
                return nil
            }
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            parent.isLoading = false
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            parent.isLoading = false
        }
    }
}
#endif

import XCTest
@testable import ConfluoCore

final class WebViewHostPolicyTests: XCTestCase {
    func testHostMatchesDomainLabelBoundaries() {
        XCTAssertTrue(WebViewHostPolicy.hostMatchesDomain("ebay.it", domain: "ebay.it"))
        XCTAssertTrue(WebViewHostPolicy.hostMatchesDomain("www.ebay.it", domain: "ebay.it"))
        XCTAssertTrue(WebViewHostPolicy.hostMatchesDomain("SIGNIN.EBAY.IT.", domain: "ebay.it"))
        XCTAssertFalse(WebViewHostPolicy.hostMatchesDomain("ebay.evil.com", domain: "ebay.it"))
        XCTAssertFalse(WebViewHostPolicy.hostMatchesDomain("notebay.it", domain: "ebay.it"))
        XCTAssertFalse(WebViewHostPolicy.hostMatchesDomain(nil, domain: "ebay.it"))
        XCTAssertFalse(WebViewHostPolicy.hostMatchesDomain("", domain: "ebay.it"))
    }

    func testMarketplaceAllowedNavigationHosts() {
        XCTAssertTrue(WebViewHostPolicy.isAllowedSubitoNavigationHost("areariservata.subito.it"))
        XCTAssertTrue(WebViewHostPolicy.isAllowedSubitoNavigationHost("login.adevinta.com"))
        XCTAssertFalse(WebViewHostPolicy.isAllowedSubitoNavigationHost("evil-subito.it"))

        XCTAssertTrue(WebViewHostPolicy.isAllowedVintedNavigationHost("www.vinted.it"))
        XCTAssertTrue(WebViewHostPolicy.isAllowedVintedNavigationHost("accounts.google.com"))
        XCTAssertFalse(WebViewHostPolicy.isAllowedVintedNavigationHost("phishing.example.com"))

        XCTAssertTrue(WebViewHostPolicy.isAllowedAirbnbNavigationHost("www.airbnb.it"))
        XCTAssertTrue(WebViewHostPolicy.isAllowedAirbnbNavigationHost("client-api.arkoselabs.com"))
        XCTAssertFalse(WebViewHostPolicy.isAllowedAirbnbNavigationHost("airbnb.attacker.net"))

        XCTAssertTrue(WebViewHostPolicy.isAllowedWallapopNavigationHost("it.wallapop.com"))
        XCTAssertTrue(WebViewHostPolicy.isWallapopWebHost("it.wallapop.com"))
        XCTAssertFalse(WebViewHostPolicy.isWallapopWebHost("auth.wallapop.com"))
        XCTAssertTrue(WebViewHostPolicy.isWallapopAuthPath("/oauth/callback"))
        XCTAssertFalse(WebViewHostPolicy.isWallapopAuthPath("/app/chat"))

        XCTAssertTrue(
            WebViewHostPolicy.isAllowedEbayNavigationHost(
                "callback.example.org",
                oauthRedirectHost: "callback.example.org"
            )
        )
        XCTAssertFalse(WebViewHostPolicy.isAllowedEbayNavigationHost("callback.example.org"))
    }

    func testUnifiedAllowedNavigationURL() throws {
        let validSubito = try XCTUnwrap(URL(string: "https://areariservata.subito.it/login"))
        let cleartextHttp = try XCTUnwrap(URL(string: "http://areariservata.subito.it/login"))
        let invalidScheme = try XCTUnwrap(URL(string: "javascript:alert(1)"))
        let foreignHost = try XCTUnwrap(URL(string: "https://attacker.example.com/login"))

        XCTAssertTrue(WebViewHostPolicy.isAllowedNavigation(url: validSubito, for: .subito))
        XCTAssertFalse(WebViewHostPolicy.isAllowedNavigation(url: cleartextHttp, for: .subito))
        XCTAssertFalse(WebViewHostPolicy.isAllowedNavigation(url: invalidScheme, for: .subito))
        XCTAssertFalse(WebViewHostPolicy.isAllowedNavigation(url: foreignHost, for: .subito))
        XCTAssertFalse(WebViewHostPolicy.isAllowedNavigation(url: validSubito, for: .whatsapp))
    }

    func testEbayAndAirbnbPathHelpers() {
        XCTAssertTrue(WebViewHostPolicy.isEbayAuthOrErrorURL(host: "signin.ebay.it", path: "/"))
        XCTAssertFalse(WebViewHostPolicy.isEbayAuthOrErrorURL(host: "www.ebay.it", path: "/cnt/ViewMessage"))
        XCTAssertTrue(WebViewHostPolicy.isEbayInboxOrAccountPath("/cnt/ViewMessage"))

        XCTAssertTrue(WebViewHostPolicy.isAirbnbAuthOrErrorURL(host: "www.airbnb.it", path: "/login"))
        XCTAssertFalse(WebViewHostPolicy.isAirbnbAuthOrErrorURL(host: "www.airbnb.it", path: "/guest/messages"))
        XCTAssertTrue(WebViewHostPolicy.isAirbnbInboxOrAccountPath("/guest/messages"))
    }

    func testOAuthCallbackValidation() {
        let redirect = WebViewHostPolicy.URLParts(
            scheme: "https",
            host: "bridge.example.org",
            port: 443,
            path: "/ebay/oauth/callback/"
        )
        let goodCallback = WebViewHostPolicy.URLParts(
            scheme: "https",
            host: "bridge.example.org",
            port: 443,
            path: "/ebay/oauth/callback",
            state: "xyz123"
        )
        let wrongState = WebViewHostPolicy.URLParts(
            scheme: "https",
            host: "bridge.example.org",
            port: 443,
            path: "/ebay/oauth/callback",
            state: "tampered"
        )

        XCTAssertTrue(
            WebViewHostPolicy.isAcceptedOAuthCallback(
                callback: goodCallback,
                expectedState: "xyz123",
                redirect: redirect
            )
        )
        XCTAssertFalse(
            WebViewHostPolicy.isAcceptedOAuthCallback(
                callback: wrongState,
                expectedState: "xyz123",
                redirect: redirect
            )
        )
    }
}

package relay_test

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/baldarn/confluo/relay/internal/client"
	"github.com/baldarn/confluo/relay/internal/policy"
	"github.com/baldarn/confluo/relay/internal/server"
	"github.com/baldarn/confluo/relay/internal/store"
)

func TestPolicyAllowlist(t *testing.T) {
	cases := []struct {
		in     string
		target policy.Target
		out    string
	}{
		{"/_matrix/client/versions", policy.TargetSynapse, "/_matrix/client/versions"},
		{"/_matrix/client/v3/sync", policy.TargetSynapse, "/_matrix/client/v3/sync"},
		{"/_matrix/media/v3/download/a/b", policy.TargetSynapse, "/_matrix/media/v3/download/a/b"},
		{"/.well-known/matrix/client", policy.TargetSynapse, "/.well-known/matrix/client"},
		{"/_confluo/stt/transcribe", policy.TargetStt, "/transcribe"},
		{"/_confluo/stt/transcriptions/$ev1", policy.TargetStt, "/transcriptions/$ev1"},
		{"/_matrix/federation/v1/version", policy.TargetDeny, ""},
		{"/_synapse/admin/v1/users", policy.TargetDeny, ""},
		{"/index.html", policy.TargetDeny, ""},
		{"/_matrix/client/../../etc/passwd", policy.TargetDeny, ""},
	}
	for _, tc := range cases {
		gotTarget, gotPath := policy.RoutePath(tc.in)
		if gotTarget != tc.target || gotPath != tc.out {
			t.Errorf("RoutePath(%q) = (%q, %q), want (%q, %q)", tc.in, gotTarget, gotPath, tc.target, tc.out)
		}
	}
}

func TestEndToEndRelayTunnelAndBilling(t *testing.T) {
	// Mock local Synapse and STT backends on user's home PC.
	mockSynapse := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/_matrix/client/versions" {
			w.Header().Set("Content-Type", "application/json")
			_, _ = w.Write([]byte(`{"versions":["v1.11"],"unstable_features":{"org.matrix.simplified_msc3575":true}}`))
			return
		}
		http.NotFound(w, r)
	}))
	defer mockSynapse.Close()

	mockStt := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Stt-Path", r.URL.Path)
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"text":"ciao"}`))
	}))
	defer mockStt.Close()

	now := time.Date(2026, 12, 11, 10, 0, 0, 0, time.UTC)
	st, err := store.New("")
	if err != nil {
		t.Fatal(err)
	}
	st.SetClock(func() time.Time { return now })

	webhookSecret := "test-billing-secret"
	relaySrv := server.New(server.Config{
		BaseDomain:    "relay.confluo.app",
		WebhookSecret: webhookSecret,
	}, st)
	ts := httptest.NewServer(relaySrv)
	defer ts.Close()

	// 1. Provision a 30-day free trial.
	resp, err := http.Post(ts.URL+"/api/v1/trials", "application/json", nil)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("expected 201 Created, got %d", resp.StatusCode)
	}
	var trial struct {
		Slug           string        `json:"slug"`
		Domain         string        `json:"domain"`
		Token          string        `json:"token"`
		TrialExpiresAt string        `json:"trial_expires_at"`
		Pricing        store.Pricing `json:"pricing"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&trial); err != nil {
		t.Fatal(err)
	}
	if trial.Pricing.TrialDays != 30 || trial.Pricing.MonthlyEUR != 2.99 || trial.Pricing.YearlyEUR != 29.00 {
		t.Fatalf("unexpected pricing: %+v", trial.Pricing)
	}

	// 2. Start the home-PC relay client.
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cl := client.New(client.Config{
		RelayURL:        ts.URL,
		Token:           trial.Token,
		SynapseUpstream: mockSynapse.URL,
		SttUpstream:     mockStt.URL,
		PingInterval:    5 * time.Second,
	})
	go func() { _ = cl.Run(ctx) }()

	// Wait until status reports connected=true.
	deadline := time.Now().Add(3 * time.Second)
	connected := false
	for time.Now().Before(deadline) {
		req, _ := http.NewRequest(http.MethodGet, ts.URL+"/api/v1/status", nil)
		req.Header.Set("Authorization", "Bearer "+trial.Token)
		r, err := http.DefaultClient.Do(req)
		if err == nil {
			var stResp struct {
				Connected bool `json:"connected"`
			}
			_ = json.NewDecoder(r.Body).Decode(&stResp)
			_ = r.Body.Close()
			if stResp.Connected {
				connected = true
				break
			}
		}
		time.Sleep(50 * time.Millisecond)
	}
	if !connected {
		t.Fatal("relay client did not connect in time")
	}

	// 3. Mobile app hits Matrix client endpoint through subdomain.
	req, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	req.Host = trial.Domain
	mResp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(mResp.Body)
	_ = mResp.Body.Close()
	if mResp.StatusCode != http.StatusOK || !bytes.Contains(body, []byte("simplified_msc3575")) {
		t.Fatalf("unexpected matrix response (%d): %s", mResp.StatusCode, string(body))
	}

	// 4. STT route works and strips /_confluo/stt prefix.
	sttReq, _ := http.NewRequest(http.MethodPost, ts.URL+"/_confluo/stt/transcribe", bytes.NewBufferString("audio"))
	sttReq.Host = trial.Domain
	sResp, err := http.DefaultClient.Do(sttReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = sResp.Body.Close()
	if sResp.StatusCode != http.StatusOK || sResp.Header.Get("X-Stt-Path") != "/transcribe" {
		t.Fatalf("unexpected stt response: status=%d path=%q", sResp.StatusCode, sResp.Header.Get("X-Stt-Path"))
	}

	// 5. Federation, double-encoded traversal, and arbitrary web paths are blocked.
	badReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/federation/v1/version", nil)
	badReq.Host = trial.Domain
	bResp, err := http.DefaultClient.Do(badReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = bResp.Body.Close()
	if bResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 Forbidden for federation path, got %d", bResp.StatusCode)
	}

	dblReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/%252e%252e/%252e%252e/_synapse/admin/v1/users", nil)
	dblReq.Host = trial.Domain
	dResp, err := http.DefaultClient.Do(dblReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = dResp.Body.Close()
	if dResp.StatusCode == http.StatusOK {
		t.Fatalf("double-encoded traversal must not succeed, got %d", dResp.StatusCode)
	}

	// 6. After 31 days without payment, relay returns 402 Payment Required.
	now = now.Add(31 * 24 * time.Hour)
	expReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	expReq.Host = trial.Domain
	eResp, err := http.DefaultClient.Do(expReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = eResp.Body.Close()
	if eResp.StatusCode != http.StatusPaymentRequired {
		t.Fatalf("expected 402 Payment Required after trial expiry, got %d", eResp.StatusCode)
	}

	// 7. Verified billing webhook reactivates the account.
	paidUntil := now.Add(365 * 24 * time.Hour)
	whBody, _ := json.Marshal(map[string]any{
		"slug":       trial.Slug,
		"event":      "subscription.active",
		"paid_until": paidUntil.Format(time.RFC3339),
	})
	mac := hmac.New(sha256.New, []byte(webhookSecret))
	mac.Write(whBody)
	sig := "sha256=" + hex.EncodeToString(mac.Sum(nil))

	whReq, _ := http.NewRequest(http.MethodPost, ts.URL+"/api/v1/webhooks/billing", bytes.NewReader(whBody))
	whReq.Header.Set("Content-Type", "application/json")
	whReq.Header.Set("X-Confluo-Signature", sig)
	wResp, err := http.DefaultClient.Do(whReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = wResp.Body.Close()
	if wResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 OK from billing webhook, got %d", wResp.StatusCode)
	}

	// 8. Access is restored immediately.
	okReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	okReq.Host = trial.Domain
	rResp, err := http.DefaultClient.Do(okReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = rResp.Body.Close()
	if rResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 OK after billing activation, got %d", rResp.StatusCode)
	}

	// 9. Admin endpoints are not exposed on the public listener.
	pubAdminResp, err := http.Get(ts.URL + "/admin/summary")
	if err != nil {
		t.Fatal(err)
	}
	_ = pubAdminResp.Body.Close()
	if pubAdminResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 on public /admin/summary, got %d", pubAdminResp.StatusCode)
	}

	// 10. Dedicated AdminHandler requires token and reports live stats and UI.
	adminToken := "super-secret-admin-token"
	adminTS := httptest.NewServer(relaySrv.AdminHandler(adminToken))
	defer adminTS.Close()

	unauthResp, err := http.Get(adminTS.URL + "/admin/summary")
	if err != nil {
		t.Fatal(err)
	}
	_ = unauthResp.Body.Close()
	if unauthResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 without admin token, got %d", unauthResp.StatusCode)
	}

	sumReq, _ := http.NewRequest(http.MethodGet, adminTS.URL+"/admin/summary", nil)
	sumReq.Header.Set("Authorization", "Bearer "+adminToken)
	sumResp, err := http.DefaultClient.Do(sumReq)
	if err != nil {
		t.Fatal(err)
	}
	defer sumResp.Body.Close()
	if sumResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 from /admin/summary, got %d", sumResp.StatusCode)
	}
	var summary server.AdminSummary
	if err := json.NewDecoder(sumResp.Body).Decode(&summary); err != nil {
		t.Fatal(err)
	}
	if summary.Counts.AccountsTotal != 1 || summary.Counts.Connected != 1 || summary.Counts.Active != 1 {
		t.Fatalf("unexpected admin counts: %+v", summary.Counts)
	}
	if summary.Totals.Requests < 3 || summary.Totals.BytesOut == 0 {
		t.Fatalf("unexpected admin totals: %+v", summary.Totals)
	}
	if len(summary.Accounts) != 1 || summary.Accounts[0].Slug != trial.Slug || !summary.Accounts[0].Connected {
		t.Fatalf("unexpected admin accounts: %+v", summary.Accounts)
	}

	// Login flow for /admin/ui sets cookie and serves dashboard HTML.
	noRedirectClient := &http.Client{
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
	form := url.Values{"token": {adminToken}}
	loginResp, err := noRedirectClient.PostForm(adminTS.URL+"/admin/login", form)
	if err != nil {
		t.Fatal(err)
	}
	_ = loginResp.Body.Close()
	if loginResp.StatusCode != http.StatusSeeOther || len(loginResp.Cookies()) == 0 {
		t.Fatalf("expected 303 + cookie on /admin/login, got %d", loginResp.StatusCode)
	}
	uiReq, _ := http.NewRequest(http.MethodGet, adminTS.URL+"/admin/ui", nil)
	for _, c := range loginResp.Cookies() {
		uiReq.AddCookie(c)
	}
	uiResp, err := http.DefaultClient.Do(uiReq)
	if err != nil {
		t.Fatal(err)
	}
	uiBody, _ := io.ReadAll(uiResp.Body)
	_ = uiResp.Body.Close()
	if uiResp.StatusCode != http.StatusOK || !strings.Contains(string(uiBody), "Confluo Relay Ops") {
		t.Fatalf("unexpected /admin/ui response: status=%d", uiResp.StatusCode)
	}

	// Disconnect client and confirm connected count drops to 0.
	cancel()
	deadline = time.Now().Add(3 * time.Second)
	disconnected := false
	for time.Now().Before(deadline) {
		if relaySrv.BuildAdminSummary().Counts.Connected == 0 {
			disconnected = true
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if !disconnected {
		t.Fatal("expected connected count to drop to 0 after client cancel")
	}
}

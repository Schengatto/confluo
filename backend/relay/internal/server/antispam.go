package server

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/baldarn/confluo/relay/internal/store"
)

const (
	DefaultPoWDifficulty            = 20
	DefaultPoWTTL                   = 5 * time.Minute
	DefaultMaxTrialsPerIPPerHour    = 2
	DefaultMaxTrialsPerSubnetPerDay = 5
	DefaultMaxTrialsGlobalPerHour   = 30
	DefaultMaxTrialsGlobalPerDay    = 100
	DefaultMaxChallengesPerSubnetHr = 40
	maxChallengeTrackEntries        = 10000
)

type powChallenge struct {
	Challenge  string `json:"challenge"`
	Difficulty int    `json:"difficulty"`
	ExpiresAt  int64  `json:"expires_at"`
	Signature  string `json:"signature"`
}

type createTrialRequest struct {
	Challenge  string `json:"challenge"`
	Difficulty int    `json:"difficulty"`
	ExpiresAt  int64  `json:"expires_at"`
	Signature  string `json:"signature"`
	Nonce      string `json:"nonce"`
}

func generateRandomSecret() []byte {
	b := make([]byte, 32)
	_, _ = rand.Read(b)
	return b
}

func (s *Server) signChallenge(challenge string, difficulty int, expiresAt int64) string {
	mac := hmac.New(sha256.New, s.powSecret)
	_, _ = fmt.Fprintf(mac, "%s:%d:%d", challenge, difficulty, expiresAt)
	return hex.EncodeToString(mac.Sum(nil))
}

func hasLeadingZeroBits(digest [32]byte, bits int) bool {
	if bits <= 0 {
		return true
	}
	if bits > 256 {
		return false
	}
	fullBytes := bits / 8
	remBits := bits % 8
	for i := 0; i < fullBytes; i++ {
		if digest[i] != 0 {
			return false
		}
	}
	if remBits > 0 {
		mask := byte(0xFF << (8 - remBits))
		if digest[fullBytes]&mask != 0 {
			return false
		}
	}
	return true
}

func isTrustedProxy(ip net.IP) bool {
	if ip == nil {
		return false
	}
	return ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast()
}

func clientIP(r *http.Request) net.IP {
	host := stripPort(r.RemoteAddr)
	peer := net.ParseIP(host)
	if peer == nil {
		return nil
	}
	if !isTrustedProxy(peer) {
		return peer
	}
	if xffValues := r.Header.Values("X-Forwarded-For"); len(xffValues) > 0 {
		var fallback net.IP
		for hi := len(xffValues) - 1; hi >= 0; hi-- {
			parts := strings.Split(xffValues[hi], ",")
			for i := len(parts) - 1; i >= 0; i-- {
				cand := net.ParseIP(strings.TrimSpace(parts[i]))
				if cand == nil {
					continue
				}
				if fallback == nil {
					fallback = cand
				}
				if !isTrustedProxy(cand) {
					return cand
				}
			}
		}
		if fallback != nil {
			return fallback
		}
	}
	if xri := strings.TrimSpace(r.Header.Get("X-Real-IP")); xri != "" {
		if cand := net.ParseIP(xri); cand != nil {
			return cand
		}
	}
	return peer
}

func subnetKey(ip net.IP) string {
	if ip == nil {
		return "unknown"
	}
	if ip4 := ip.To4(); ip4 != nil {
		return fmt.Sprintf("%d.%d.%d.0/24", ip4[0], ip4[1], ip4[2])
	}
	return ip.Mask(net.CIDRMask(48, 128)).String() + "/48"
}

func pruneTimestamps(list []time.Time, cutoff time.Time) []time.Time {
	kept := list[:0]
	for _, ts := range list {
		if ts.After(cutoff) {
			kept = append(kept, ts)
		}
	}
	return kept
}

func (s *Server) allowChallengeRequest(subKey string) bool {
	now := s.store.Now()
	cutoff := now.Add(-1 * time.Hour)

	s.trialMu.Lock()
	defer s.trialMu.Unlock()
	if _, exists := s.challengeHits[subKey]; !exists && len(s.challengeHits) >= maxChallengeTrackEntries {
		for k, hits := range s.challengeHits {
			if kept := pruneTimestamps(hits, cutoff); len(kept) == 0 {
				delete(s.challengeHits, k)
			} else {
				s.challengeHits[k] = kept
			}
		}
		if len(s.challengeHits) >= maxChallengeTrackEntries {
			return false
		}
	}
	kept := pruneTimestamps(s.challengeHits[subKey], cutoff)
	if len(kept) >= DefaultMaxChallengesPerSubnetHr {
		s.challengeHits[subKey] = kept
		return false
	}
	s.challengeHits[subKey] = append(kept, now)
	return true
}

func (s *Server) checkTrialLimitsLocked(now time.Time, ipKey, subKey string) (bool, string) {
	hourCutoff := now.Add(-1 * time.Hour)
	dayCutoff := now.Add(-24 * time.Hour)

	ipKept := pruneTimestamps(s.trialHits[ipKey], hourCutoff)
	if len(ipKept) == 0 {
		delete(s.trialHits, ipKey)
	} else {
		s.trialHits[ipKey] = ipKept
	}
	if s.cfg.MaxTrialsPerIPPerHour > 0 && len(ipKept) >= s.cfg.MaxTrialsPerIPPerHour {
		return false, "too many trial requests from this IP, try again later"
	}

	subKept := pruneTimestamps(s.subnetHits[subKey], dayCutoff)
	if len(subKept) == 0 {
		delete(s.subnetHits, subKey)
	} else {
		s.subnetHits[subKey] = subKept
	}
	if s.cfg.MaxTrialsPerSubnetPerDay > 0 && len(subKept) >= s.cfg.MaxTrialsPerSubnetPerDay {
		return false, "too many trial requests from this network, try again tomorrow"
	}

	s.globalHits = pruneTimestamps(s.globalHits, dayCutoff)
	if s.cfg.MaxTrialsGlobalPerDay > 0 && len(s.globalHits) >= s.cfg.MaxTrialsGlobalPerDay {
		return false, "daily trial provisioning limit reached, try again tomorrow"
	}
	globalLastHour := 0
	for _, ts := range s.globalHits {
		if ts.After(hourCutoff) {
			globalLastHour++
		}
	}
	if s.cfg.MaxTrialsGlobalPerHour > 0 && globalLastHour >= s.cfg.MaxTrialsGlobalPerHour {
		return false, "hourly trial provisioning limit reached, try again later"
	}

	return true, ""
}

func (s *Server) handleTrialChallenge(w http.ResponseWriter, r *http.Request) {
	subKey := subnetKey(clientIP(r))
	if !s.allowChallengeRequest(subKey) {
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"error": "too many challenge requests, try again later"})
		return
	}

	var nonceBytes [16]byte
	if _, err := rand.Read(nonceBytes[:]); err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "failed to generate challenge"})
		return
	}
	challenge := hex.EncodeToString(nonceBytes[:])
	diff := s.cfg.PoWDifficulty
	if s.cfg.DisablePoW {
		diff = 0
	}
	expiresAt := s.store.Now().Add(s.cfg.PoWTTL).Unix()
	sig := s.signChallenge(challenge, diff, expiresAt)

	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, powChallenge{
		Challenge:  challenge,
		Difficulty: diff,
		ExpiresAt:  expiresAt,
		Signature:  sig,
	})
}

func (s *Server) verifyPoW(req createTrialRequest, now time.Time) error {
	if s.cfg.DisablePoW {
		return nil
	}
	if req.Challenge == "" || req.Signature == "" || req.Nonce == "" {
		return errors.New("proof-of-work challenge solution required")
	}
	if len(req.Challenge) > 128 || len(req.Nonce) > 128 {
		return errors.New("invalid proof-of-work parameters")
	}
	if req.Difficulty < s.cfg.PoWDifficulty {
		return errors.New("proof-of-work difficulty too low")
	}
	if now.Unix() >= req.ExpiresAt {
		return errors.New("proof-of-work challenge expired")
	}
	expectedSig := s.signChallenge(req.Challenge, req.Difficulty, req.ExpiresAt)
	if !hmac.Equal([]byte(req.Signature), []byte(expectedSig)) {
		return errors.New("invalid proof-of-work challenge signature")
	}
	digest := sha256.Sum256([]byte(req.Challenge + ":" + req.Nonce))
	if !hasLeadingZeroBits(digest, req.Difficulty) {
		return errors.New("invalid proof-of-work solution")
	}
	return nil
}

func (s *Server) handleCreateTrial(w http.ResponseWriter, r *http.Request) {
	ip := clientIP(r)
	ipKey := "unknown"
	if ip != nil {
		ipKey = ip.String()
	}
	subKey := subnetKey(ip)
	now := s.store.Now()

	// Fast-path rate limit check before reading body / verifying PoW.
	s.trialMu.Lock()
	allowed, reason := s.checkTrialLimitsLocked(now, ipKey, subKey)
	s.trialMu.Unlock()
	if !allowed {
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"error": reason})
		return
	}

	var req createTrialRequest
	if !s.cfg.DisablePoW {
		rc := http.NewResponseController(w)
		_ = rc.SetReadDeadline(time.Now().Add(5 * time.Second))
		body, err := io.ReadAll(io.LimitReader(r.Body, 4096))
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "failed to read request body"})
			return
		}
		if err := json.Unmarshal(body, &req); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid JSON payload; proof-of-work solution required"})
			return
		}
		now = s.store.Now()
		if err := s.verifyPoW(req, now); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
	} else {
		now = s.store.Now()
	}

	// Atomically re-check rate limits, prevent PoW replay, and record hit.
	s.trialMu.Lock()
	allowed, reason = s.checkTrialLimitsLocked(now, ipKey, subKey)
	if !allowed {
		s.trialMu.Unlock()
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"error": reason})
		return
	}
	if !s.cfg.DisablePoW {
		if _, used := s.usedChallenges[req.Challenge]; used {
			s.trialMu.Unlock()
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "proof-of-work challenge already used"})
			return
		}
		s.usedChallenges[req.Challenge] = time.Unix(req.ExpiresAt, 0).UTC()
	}
	s.trialHits[ipKey] = append(s.trialHits[ipKey], now)
	s.subnetHits[subKey] = append(s.subnetHits[subKey], now)
	s.globalHits = append(s.globalHits, now)
	s.trialMu.Unlock()

	acc, token, err := s.store.CreateTrial()
	if err != nil {
		// Roll back rate-limit counters so failed provisioning does not burn quotas.
		s.trialMu.Lock()
		s.trialHits[ipKey] = removeTimestamp(s.trialHits[ipKey], now)
		s.subnetHits[subKey] = removeTimestamp(s.subnetHits[subKey], now)
		s.globalHits = removeTimestamp(s.globalHits, now)
		s.trialMu.Unlock()
		if errors.Is(err, store.ErrStoreFull) {
			writeJSON(w, http.StatusServiceUnavailable, map[string]any{"error": "relay trial capacity reached, try again later"})
			return
		}
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "failed to provision trial"})
		return
	}
	domain := fmt.Sprintf("%s.%s", acc.Slug, s.cfg.BaseDomain)
	writeJSON(w, http.StatusCreated, map[string]any{
		"slug":             acc.Slug,
		"domain":           domain,
		"homeserver_url":   "https://" + domain,
		"token":            token,
		"status":           "trial",
		"trial_expires_at": acc.TrialExpiresAt.Format(time.RFC3339),
		"checkout_url":     s.cfg.CheckoutBase + acc.Slug,
		"pricing":          store.DefaultPricing(),
	})
}

func removeTimestamp(list []time.Time, target time.Time) []time.Time {
	for i := len(list) - 1; i >= 0; i-- {
		if list[i].Equal(target) {
			return append(list[:i], list[i+1:]...)
		}
	}
	return list
}

// RunGCOnce prunes stale/never-connected accounts and expired anti-spam tracking maps.
func (s *Server) RunGCOnce() int {
	now := s.store.Now()
	removedSlugs := s.store.PruneStale(s.cfg.NeverConnectedTTL, s.cfg.ExpiredAccountTTL)
	if len(removedSlugs) > 0 {
		s.mu.Lock()
		for _, slug := range removedSlugs {
			delete(s.stats, slug)
		}
		s.mu.Unlock()
	}

	hourCutoff := now.Add(-1 * time.Hour)
	dayCutoff := now.Add(-24 * time.Hour)

	s.trialMu.Lock()
	for k, hits := range s.trialHits {
		if kept := pruneTimestamps(hits, hourCutoff); len(kept) == 0 {
			delete(s.trialHits, k)
		} else {
			s.trialHits[k] = kept
		}
	}
	for k, hits := range s.challengeHits {
		if kept := pruneTimestamps(hits, hourCutoff); len(kept) == 0 {
			delete(s.challengeHits, k)
		} else {
			s.challengeHits[k] = kept
		}
	}
	for k, hits := range s.subnetHits {
		if kept := pruneTimestamps(hits, dayCutoff); len(kept) == 0 {
			delete(s.subnetHits, k)
		} else {
			s.subnetHits[k] = kept
		}
	}
	s.globalHits = pruneTimestamps(s.globalHits, dayCutoff)
	for ch, exp := range s.usedChallenges {
		if !exp.After(now) {
			delete(s.usedChallenges, ch)
		}
	}
	s.trialMu.Unlock()

	if len(removedSlugs) > 0 {
		log.Printf("relay: pruned %d stale account(s)", len(removedSlugs))
	}
	return len(removedSlugs)
}

// StartGC launches a periodic background garbage collector until ctx is canceled.
// It waits one full interval before the first sweep so existing clients can reconnect
// after a server restart or upgrade and populate LastConnectedAt.
func (s *Server) StartGC(ctx context.Context, interval time.Duration) {
	if interval <= 0 {
		interval = 1 * time.Hour
	}
	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				s.RunGCOnce()
			}
		}
	}()
}

package store

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

const (
	DefaultTrialDays  = 30
	MonthlyPriceEUR   = 2.99
	YearlyPriceEUR    = 29.00
	DefaultCurrency   = "EUR"
)

type Pricing struct {
	TrialDays  int     `json:"trial_days"`
	MonthlyEUR float64 `json:"monthly_eur"`
	YearlyEUR  float64 `json:"yearly_eur"`
	Currency   string  `json:"currency"`
}

func DefaultPricing() Pricing {
	return Pricing{
		TrialDays:  DefaultTrialDays,
		MonthlyEUR: MonthlyPriceEUR,
		YearlyEUR:  YearlyPriceEUR,
		Currency:   DefaultCurrency,
	}
}

type Account struct {
	Slug           string    `json:"slug"`
	TokenHash      string    `json:"token_hash"`
	CreatedAt      time.Time `json:"created_at"`
	TrialExpiresAt time.Time `json:"trial_expires_at"`
	PaidUntil      time.Time `json:"paid_until,omitempty"`
	Suspended      bool      `json:"suspended,omitempty"`
}

// EffectiveStatus returns "suspended", "active", "trial", or "expired".
func (a Account) EffectiveStatus(now time.Time) string {
	if a.Suspended {
		return "suspended"
	}
	if !a.PaidUntil.IsZero() && now.Before(a.PaidUntil) {
		return "active"
	}
	if now.Before(a.TrialExpiresAt) {
		return "trial"
	}
	return "expired"
}

func (a Account) DaysRemaining(now time.Time) int {
	var until time.Time
	if !a.PaidUntil.IsZero() && a.PaidUntil.After(a.TrialExpiresAt) {
		until = a.PaidUntil
	} else {
		until = a.TrialExpiresAt
	}
	if !now.Before(until) {
		return 0
	}
	d := until.Sub(now)
	days := int(d.Hours() / 24)
	if d%(24*time.Hour) > 0 {
		days++
	}
	return days
}

type Store struct {
	mu       sync.RWMutex
	path     string
	accounts map[string]Account // keyed by slug
	nowFunc  func() time.Time
}

func New(path string) (*Store, error) {
	s := &Store{
		path:     path,
		accounts: make(map[string]Account),
		nowFunc:  time.Now,
	}
	if path != "" {
		if err := s.load(); err != nil && !os.IsNotExist(err) {
			return nil, err
		}
	}
	return s, nil
}

func (s *Store) SetClock(fn func() time.Time) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.nowFunc = fn
}

func (s *Store) Now() time.Time {
	s.mu.RLock()
	fn := s.nowFunc
	s.mu.RUnlock()
	return fn().UTC()
}

func (s *Store) load() error {
	data, err := os.ReadFile(s.path)
	if err != nil {
		return err
	}
	var list []Account
	if err := json.Unmarshal(data, &list); err != nil {
		return err
	}
	for _, acc := range list {
		s.accounts[acc.Slug] = acc
	}
	return nil
}

func (s *Store) saveLocked() error {
	if s.path == "" {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	list := make([]Account, 0, len(s.accounts))
	for _, acc := range s.accounts {
		list = append(list, acc)
	}
	data, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.path)
}

func randomHex(n int) (string, error) {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return hex.EncodeToString(b), nil
}

func hashToken(token string) string {
	sum := sha256.Sum256([]byte(token))
	return hex.EncodeToString(sum[:])
}

// CreateTrial allocates a new relay slug with a 30-day free trial.
func (s *Store) CreateTrial() (Account, string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	var slug string
	for range 10 {
		suffix, err := randomHex(5)
		if err != nil {
			return Account{}, "", err
		}
		candidate := "u-" + suffix
		if _, exists := s.accounts[candidate]; !exists {
			slug = candidate
			break
		}
	}
	if slug == "" {
		return Account{}, "", errors.New("could not allocate unique slug")
	}

	rawToken, err := randomHex(32)
	if err != nil {
		return Account{}, "", err
	}
	token := "cfr_" + rawToken
	now := s.nowFunc().UTC()
	acc := Account{
		Slug:           slug,
		TokenHash:      hashToken(token),
		CreatedAt:      now,
		TrialExpiresAt: now.Add(DefaultTrialDays * 24 * time.Hour),
	}
	s.accounts[slug] = acc
	if err := s.saveLocked(); err != nil {
		delete(s.accounts, slug)
		return Account{}, "", err
	}
	return acc, token, nil
}

func (s *Store) GetBySlug(slug string) (Account, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	acc, ok := s.accounts[slug]
	return acc, ok
}

// List returns a copy of all accounts sorted by creation time (newest first).
func (s *Store) List() []Account {
	s.mu.RLock()
	list := make([]Account, 0, len(s.accounts))
	for _, acc := range s.accounts {
		list = append(list, acc)
	}
	s.mu.RUnlock()
	sort.Slice(list, func(i, j int) bool {
		if !list[i].CreatedAt.Equal(list[j].CreatedAt) {
			return list[i].CreatedAt.After(list[j].CreatedAt)
		}
		return list[i].Slug < list[j].Slug
	})
	return list
}

func (s *Store) Authenticate(token string) (Account, bool) {
	if token == "" {
		return Account{}, false
	}
	target := []byte(hashToken(token))
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, acc := range s.accounts {
		if subtle.ConstantTimeCompare([]byte(acc.TokenHash), target) == 1 {
			return acc, true
		}
	}
	return Account{}, false
}

// ApplyBillingEvent updates paid status from a verified billing webhook.
func (s *Store) ApplyBillingEvent(slug, event string, paidUntil time.Time) (Account, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	acc, ok := s.accounts[slug]
	if !ok {
		return Account{}, os.ErrNotExist
	}
	switch event {
	case "subscription.active", "subscription.renewed":
		if paidUntil.IsZero() {
			paidUntil = s.nowFunc().UTC().Add(30 * 24 * time.Hour)
		}
		acc.PaidUntil = paidUntil.UTC()
		acc.Suspended = false
	case "subscription.canceled":
		acc.PaidUntil = time.Time{}
	case "account.suspended":
		acc.Suspended = true
	default:
		return Account{}, errors.New("unsupported billing event")
	}
	s.accounts[slug] = acc
	if err := s.saveLocked(); err != nil {
		return Account{}, err
	}
	return acc, nil
}

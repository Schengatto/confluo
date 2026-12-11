package client

import (
	"bufio"
	"bytes"
	"context"
	"crypto/tls"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"

	"github.com/baldarn/confluo/relay/internal/policy"
	"github.com/baldarn/confluo/relay/internal/protocol"
)

type Config struct {
	RelayURL        string // e.g. "https://relay.confluo.app"
	Token           string
	SynapseUpstream string // e.g. "http://synapse:8008"
	NtfyUpstream    string // e.g. "http://ntfy:8090"
	SttUpstream     string // e.g. "http://confluo-stt:8092"
	PingInterval    time.Duration
}

type Client struct {
	cfg        Config
	httpClient *http.Client
}

func New(cfg Config) *Client {
	if cfg.SynapseUpstream == "" {
		cfg.SynapseUpstream = "http://synapse:8008"
	}
	if cfg.NtfyUpstream == "" {
		cfg.NtfyUpstream = "http://ntfy:80"
	}
	if cfg.SttUpstream == "" {
		cfg.SttUpstream = "http://confluo-stt:8092"
	}
	if cfg.PingInterval <= 0 {
		cfg.PingInterval = 25 * time.Second
	}
	return &Client{
		cfg: cfg,
		httpClient: &http.Client{
			Timeout: 120 * time.Second,
			CheckRedirect: func(*http.Request, []*http.Request) error {
				return http.ErrUseLastResponse
			},
		},
	}
}

// Run maintains a persistent outbound tunnel to the Confluo Relay server until ctx is cancelled.
func (c *Client) Run(ctx context.Context) error {
	backoff := time.Second
	for {
		err := c.connectAndServe(ctx)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		log.Printf("confluo-relay client: disconnected (%v), retrying in %s", err, backoff)
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(backoff):
		}
		if backoff < 30*time.Second {
			backoff *= 2
		}
	}
}

func (c *Client) connectAndServe(ctx context.Context) error {
	u, err := url.Parse(c.cfg.RelayURL)
	if err != nil {
		return fmt.Errorf("invalid relay URL: %w", err)
	}
	host := u.Host
	if !strings.Contains(host, ":") {
		if u.Scheme == "https" {
			host += ":443"
		} else {
			host += ":80"
		}
	}

	var rawConn net.Conn
	dialer := &net.Dialer{Timeout: 15 * time.Second}
	if u.Scheme == "https" {
		rawConn, err = tls.DialWithDialer(dialer, "tcp", host, &tls.Config{
			ServerName: u.Hostname(),
			MinVersion: tls.VersionTLS12,
		})
	} else {
		rawConn, err = dialer.DialContext(ctx, "tcp", host)
	}
	if err != nil {
		return err
	}
	defer rawConn.Close()

	connDone := make(chan struct{})
	defer close(connDone)
	go func() {
		select {
		case <-ctx.Done():
			_ = rawConn.Close()
		case <-connDone:
		}
	}()

	reqStr := fmt.Sprintf(
		"GET /tunnel/connect HTTP/1.1\r\nHost: %s\r\nConnection: Upgrade\r\nUpgrade: %s\r\nAuthorization: Bearer %s\r\n\r\n",
		u.Host, protocol.UpgradeProtocol, c.cfg.Token,
	)
	if _, err := rawConn.Write([]byte(reqStr)); err != nil {
		return err
	}

	br := bufio.NewReader(rawConn)
	resp, err := http.ReadResponse(br, &http.Request{Method: http.MethodGet})
	if err != nil {
		return err
	}
	if resp.StatusCode != http.StatusSwitchingProtocols {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
		_ = resp.Body.Close()
		return fmt.Errorf("relay handshake failed (%d): %s", resp.StatusCode, strings.TrimSpace(string(body)))
	}

	conn := protocol.NewConn(rawConn, br)
	log.Printf("confluo-relay client: connected to %s", c.cfg.RelayURL)

	pingDone := make(chan struct{})
	defer close(pingDone)
	go func() {
		ticker := time.NewTicker(c.cfg.PingInterval)
		defer ticker.Stop()
		for {
			select {
			case <-pingDone:
				return
			case <-ctx.Done():
				return
			case <-ticker.C:
				if err := conn.WriteFrame(protocol.Frame{Type: protocol.FramePing}); err != nil {
					_ = conn.Close()
					return
				}
			}
		}
	}()

	for {
		frame, err := conn.ReadFrame()
		if err != nil {
			return err
		}
		switch frame.Type {
		case protocol.FramePing:
			_ = conn.WriteFrame(protocol.Frame{Type: protocol.FramePong})
		case protocol.FramePong:
			// alive
		case protocol.FrameRequest:
			go c.handleRequest(ctx, conn, frame)
		}
	}
}

func (c *Client) handleRequest(ctx context.Context, conn *protocol.Conn, frame protocol.Frame) {
	var base string
	target := policy.Target(frame.Target)
	switch target {
	case policy.TargetSynapse:
		routedTarget, cleaned := policy.RoutePath(frame.Path)
		if routedTarget != policy.TargetSynapse {
			_ = conn.WriteFrame(protocol.Frame{
				Type:  protocol.FrameResponse,
				ID:    frame.ID,
				Error: "path denied by client policy",
			})
			return
		}
		frame.Path = cleaned
		base = strings.TrimRight(c.cfg.SynapseUpstream, "/")
	case policy.TargetNtfy:
		if !strings.HasPrefix(frame.Path, "/") || strings.Contains(frame.Path, "..") || strings.Contains(frame.Path, "\\") {
			_ = conn.WriteFrame(protocol.Frame{
				Type:  protocol.FrameResponse,
				ID:    frame.ID,
				Error: "invalid ntfy path",
			})
			return
		}
		base = strings.TrimRight(c.cfg.NtfyUpstream, "/")
	case policy.TargetStt:
		if !strings.HasPrefix(frame.Path, "/") || strings.Contains(frame.Path, "..") || strings.Contains(frame.Path, "\\") {
			_ = conn.WriteFrame(protocol.Frame{
				Type:  protocol.FrameResponse,
				ID:    frame.ID,
				Error: "invalid stt path",
			})
			return
		}
		base = strings.TrimRight(c.cfg.SttUpstream, "/")
	default:
		_ = conn.WriteFrame(protocol.Frame{
			Type:  protocol.FrameResponse,
			ID:    frame.ID,
			Error: "unsupported target",
		})
		return
	}

	upstreamURL, err := url.Parse(base)
	if err != nil {
		_ = conn.WriteFrame(protocol.Frame{Type: protocol.FrameResponse, ID: frame.ID, Error: err.Error()})
		return
	}
	upstreamURL.Path = frame.Path
	upstreamURL.RawPath = ""
	upstreamURL.RawQuery = frame.Query

	req, err := http.NewRequestWithContext(ctx, frame.Method, upstreamURL.String(), bytes.NewReader(frame.Body))
	if err != nil {
		_ = conn.WriteFrame(protocol.Frame{Type: protocol.FrameResponse, ID: frame.ID, Error: err.Error()})
		return
	}
	for k, vals := range frame.Headers {
		for _, v := range vals {
			req.Header.Add(k, v)
		}
	}

	resp, err := c.httpClient.Do(req)
	if err != nil {
		_ = conn.WriteFrame(protocol.Frame{Type: protocol.FrameResponse, ID: frame.ID, Error: err.Error()})
		return
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(io.LimitReader(resp.Body, protocol.MaxBodyBytes+1))
	if err != nil {
		_ = conn.WriteFrame(protocol.Frame{Type: protocol.FrameResponse, ID: frame.ID, Error: err.Error()})
		return
	}
	if len(body) > protocol.MaxBodyBytes {
		_ = conn.WriteFrame(protocol.Frame{
			Type:  protocol.FrameResponse,
			ID:    frame.ID,
			Error: "upstream response exceeds relay 20 MiB limit",
		})
		return
	}

	headers := make(map[string][]string, len(resp.Header))
	for k, vals := range resp.Header {
		headers[k] = append([]string(nil), vals...)
	}

	if err := conn.WriteFrame(protocol.Frame{
		Type:    protocol.FrameResponse,
		ID:      frame.ID,
		Status:  resp.StatusCode,
		Headers: headers,
		Body:    body,
	}); err != nil {
		_ = conn.WriteFrame(protocol.Frame{
			Type:  protocol.FrameResponse,
			ID:    frame.ID,
			Error: "failed to encode upstream response",
		})
	}
}

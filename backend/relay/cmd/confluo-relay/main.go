package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/baldarn/confluo/relay/internal/client"
	"github.com/baldarn/confluo/relay/internal/server"
	"github.com/baldarn/confluo/relay/internal/store"
)

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintf(os.Stderr, "usage: confluo-relay <server|client> [flags]\n")
		os.Exit(2)
	}

	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()

	switch os.Args[1] {
	case "server":
		runServer(ctx, os.Args[2:])
	case "client":
		runClient(ctx, os.Args[2:])
	default:
		fmt.Fprintf(os.Stderr, "unknown subcommand %q (expected server or client)\n", os.Args[1])
		os.Exit(2)
	}
}

func runServer(ctx context.Context, args []string) {
	fs := flag.NewFlagSet("server", flag.ExitOnError)
	listen := fs.String("listen", envOr("RELAY_LISTEN", ":8443"), "listen address")
	baseDomain := fs.String("base-domain", envOr("RELAY_BASE_DOMAIN", "relay.confluo.app"), "wildcard base domain")
	dataFile := fs.String("data", envOr("RELAY_DATA_FILE", "/data/accounts.json"), "accounts store path")
	checkoutBase := fs.String("checkout-base", envOr("RELAY_CHECKOUT_BASE", "https://confluo.app/relay/checkout?slug="), "billing checkout base URL")
	webhookSecret := fs.String("webhook-secret", os.Getenv("RELAY_WEBHOOK_SECRET"), "HMAC secret for billing webhooks")
	_ = fs.Parse(args)

	st, err := store.New(*dataFile)
	if err != nil {
		log.Fatalf("store init failed: %v", err)
	}
	srv := server.New(server.Config{
		BaseDomain:    *baseDomain,
		CheckoutBase:  *checkoutBase,
		WebhookSecret: *webhookSecret,
	}, st)

	httpSrv := &http.Server{
		Addr:              *listen,
		Handler:           srv,
		ReadHeaderTimeout: 10 * time.Second,
	}

	go func() {
		<-ctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = httpSrv.Shutdown(shutdownCtx)
	}()

	log.Printf("confluo-relay server listening on %s (base domain: %s)", *listen, *baseDomain)
	if err := httpSrv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("server error: %v", err)
	}
}

func runClient(ctx context.Context, args []string) {
	fs := flag.NewFlagSet("client", flag.ExitOnError)
	relayURL := fs.String("relay-url", envOr("CONFLUO_RELAY_URL", "https://relay.confluo.app"), "Confluo Relay server URL")
	token := fs.String("token", os.Getenv("CONFLUO_RELAY_TOKEN"), "Confluo Relay authentication token")
	synapse := fs.String("synapse", envOr("SYNAPSE_UPSTREAM", "http://synapse:8008"), "local Synapse upstream URL")
	ntfy := fs.String("ntfy", envOr("NTFY_UPSTREAM", "http://ntfy:80"), "local ntfy upstream URL")
	stt := fs.String("stt", envOr("STT_UPSTREAM", "http://confluo-stt:8092"), "local STT upstream URL")
	_ = fs.Parse(args)

	if *token == "" {
		log.Fatal("CONFLUO_RELAY_TOKEN (or --token) is required")
	}

	cl := client.New(client.Config{
		RelayURL:        *relayURL,
		Token:           *token,
		SynapseUpstream: *synapse,
		NtfyUpstream:    *ntfy,
		SttUpstream:     *stt,
	})
	if err := cl.Run(ctx); err != nil && ctx.Err() == nil {
		log.Fatalf("client error: %v", err)
	}
}

func envOr(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}

package policy

import (
	"path"
	"strings"
)

// Target identifies which local backend service a relayed request may reach.
type Target string

const (
	TargetDeny    Target = ""
	TargetSynapse Target = "synapse"
	TargetNtfy    Target = "ntfy"
)

const PushPrefix = "/_confluo/push"

// RoutePath enforces a strict allowlist so the relay only carries Matrix
// client-server traffic and UnifiedPush notifications. Federation, Synapse
// admin APIs, and arbitrary web hosting paths are explicitly denied.
func RoutePath(rawPath string) (Target, string) {
	if rawPath == "" {
		return TargetDeny, ""
	}
	// Reject raw traversal attempts before cleaning.
	if strings.Contains(rawPath, "..") || strings.Contains(rawPath, "\\") {
		return TargetDeny, ""
	}
	cleaned := path.Clean(rawPath)
	if !strings.HasPrefix(cleaned, "/") {
		return TargetDeny, ""
	}

	// Preserve trailing slash for Matrix endpoints that expect it.
	if strings.HasSuffix(rawPath, "/") && cleaned != "/" {
		cleaned += "/"
	}

	switch {
	case cleaned == "/.well-known/matrix/client":
		return TargetSynapse, cleaned
	case cleaned == "/_matrix/client" || strings.HasPrefix(cleaned, "/_matrix/client/"):
		return TargetSynapse, cleaned
	case cleaned == "/_matrix/media" || strings.HasPrefix(cleaned, "/_matrix/media/"):
		return TargetSynapse, cleaned
	case cleaned == PushPrefix || strings.HasPrefix(cleaned, PushPrefix+"/"):
		trimmed := strings.TrimPrefix(cleaned, PushPrefix)
		if trimmed == "" {
			trimmed = "/"
		}
		return TargetNtfy, trimmed
	default:
		return TargetDeny, ""
	}
}

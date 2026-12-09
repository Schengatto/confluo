#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

if command -v python3 >/dev/null 2>&1; then
    exec python3 "$SCRIPT_DIR/confluo_setup.py" "$@"
elif command -v python >/dev/null 2>&1; then
    exec python "$SCRIPT_DIR/confluo_setup.py" "$@"
else
    if ! command -v docker >/dev/null 2>&1; then
        echo "Errore: installa Docker (e/o Python 3) prima di continuare." >&2
        exit 1
    fi
    exec docker run --rm -it \
        -v "$SCRIPT_DIR:$SCRIPT_DIR" \
        -w "$SCRIPT_DIR" \
        -v /var/run/docker.sock:/var/run/docker.sock \
        docker:cli \
        sh -c 'apk add --no-cache python3 >/dev/null && python3 confluo_setup.py "$@"' -- "$@"
fi

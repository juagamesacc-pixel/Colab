#!/usr/bin/env bash
# Cross-compile cloudflared for Android ARM64 (with Go netdns fallback) into jniLibs/arm64-v8a/libcloudflared.so
# Usage: ./scripts/build_cloudflared_android.sh /path/to/cloudflared-src
set -euo pipefail

SRC_DIR="${1:-./cloudflared}"
OUT_DIR="app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT_DIR"

if [ ! -d "$SRC_DIR" ]; then
  echo "Clone https://github.com/cloudflare/cloudflared into $SRC_DIR first."
  exit 1
fi

cat <<'EOF' > "$SRC_DIR/android_dns_init.go"
//go:build android

package main

import (
	"context"
	"net"
	"os"
	"strings"
	"time"
)

func init() {
	servers := strings.Split(os.Getenv("CLOUDFLARED_DNS_SERVERS"), ",")
	if len(servers) == 0 || servers[0] == "" {
		servers = []string{"1.1.1.1:53", "8.8.8.8:53"}
	}
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
			d := net.Dialer{Timeout: 5 * time.Second}
			return d.DialContext(ctx, "udp", servers[0])
		},
	}
}
EOF

cd "$SRC_DIR"
CGO_ENABLED=0 GOOS=android GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o "../$OUT_DIR/libcloudflared.so" ./cmd/cloudflared
echo "Built $OUT_DIR/libcloudflared.so"

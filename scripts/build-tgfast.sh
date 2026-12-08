#!/usr/bin/env bash
# Build the tgfast gomobile AAR and place it in core/botengine/libs/.
#
# Prerequisites:
#   export GOROOT=$(go env GOROOT)
#   go install golang.org/x/mobile/cmd/gomobile@latest
#   gomobile init
#
# Usage:
#   ./scripts/build-tgfast.sh
#   ./scripts/build-tgfast.sh --debug   # keep symbols, skip stripping
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

TGFAST_DIR="$ROOT/tgfast"
OUT_DIR="$ROOT/core/botengine/libs"
AAR="$OUT_DIR/tgfast.aar"
SOURCES_JAR="$OUT_DIR/tgfast-sources.jar"

mkdir -p "$OUT_DIR"
cd "$TGFAST_DIR"

# ABI target(s). Default to every Android ABI for a release AAR; override with e.g.
# TGFAST_TARGET=android/arm64 for a fast device-local build on a low-memory host.
TARGET="${TGFAST_TARGET:-android}"

echo "→ Initialising gomobile…"
gomobile init

echo "→ Downloading Go modules…"
go mod download

# gotd/td/tg is a single huge generated package; compiling it concurrently with the rest of the
# graph spikes peak memory and the OOM killer takes out the compiler on low-RAM hosts. The defaults
# serialize package compilation (-p=1) and cap in-compiler concurrency (-c=1) so only one unit is in
# flight. A memory-rich host (CI) overrides for speed: GOFLAGS=-p=4 TGFAST_GCFLAGS= ./build-tgfast.sh
export GOFLAGS="${GOFLAGS:--p=1}"
GCFLAGS="${TGFAST_GCFLAGS-all=-c=1}"

bind_args=(-target="$TARGET" -androidapi 26 -o "$AAR" -v)
[[ -n "$GCFLAGS" ]] && bind_args+=(-gcflags="$GCFLAGS")

echo "→ Building tgfast.aar for Android (target=$TARGET, GOFLAGS=$GOFLAGS, gcflags=${GCFLAGS:-none})…"
gomobile bind "${bind_args[@]}" dev.channelcinema/tgfast

# gomobile also produces a -sources.jar; keep it alongside the AAR for IDE navigation.
if [[ -f "$TGFAST_DIR/tgfast-sources.jar" ]]; then
  mv "$TGFAST_DIR/tgfast-sources.jar" "$SOURCES_JAR"
fi

echo "✓ $AAR"

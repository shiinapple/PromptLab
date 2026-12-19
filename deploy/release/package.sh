#!/usr/bin/env bash
# Build a release bundle on a dev machine: backend JAR + frontend dist + deploy scripts.
# Usage: deploy/release/package.sh [OUTPUT_DIR]   (default: ./dist-release)
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
OUT=${1:-$ROOT/dist-release}
SHA=$(git -C "$ROOT" rev-parse --short=12 HEAD)
if [ -n "$(git -C "$ROOT" status --porcelain)" ]; then SHA="$SHA-dirty"; fi
ID="$(date -u +%Y%m%d%H%M%S)-$SHA"

(cd "$ROOT/backend" && ./mvnw -B -ntp clean verify)
(cd "$ROOT/frontend" && npm ci --silent && npm run typecheck && npm test && npm run build --silent)

# Exercise the same jar and dist that will enter the release bundle, with a local mock provider.
(cd "$ROOT/frontend" && npm run test:e2e && npm run test:accounts && npm run test:m5)

STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT
mkdir -p "$STAGE/$ID"
cp "$ROOT"/backend/target/prompt-practice-*.jar "$STAGE/$ID/prompt-practice.jar"
cp -R "$ROOT/frontend/dist" "$STAGE/$ID/frontend"
cp -R "$ROOT/deploy" "$STAGE/$ID/deploy"
printf '%s\n' "$ID" > "$STAGE/$ID/RELEASE"
mkdir -p "$OUT"
tar -C "$STAGE" -czf "$OUT/promptlab-$ID.tar.gz" "$ID"
printf '%s\n' "$OUT/promptlab-$ID.tar.gz"

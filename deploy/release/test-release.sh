#!/usr/bin/env bash
# Local script rehearsal. No live service, application data or network access.
set -euo pipefail
scripts=$(cd "$(dirname "$0")" && pwd)
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
export PROMPTLAB_ROOT="$temp/lab" RUNTIME_ENV="$temp/runtime.env" HEALTH_TIMEOUT=1
export SYSTEMCTL="$temp/service" PATH="$temp:$PATH" HEALTH_URL=local:health
mkdir -p "$PROMPTLAB_ROOT/backups" "$temp/bundles"
printf 'PROMPTLAB_JAR=%s/current/prompt-practice.jar\nPROMPTLAB_BACKUP_DIRECTORY=%s/backups\n' \
    "$PROMPTLAB_ROOT" "$PROMPTLAB_ROOT" > "$RUNTIME_ENV"
cat > "$SYSTEMCTL" <<'MOCK'
#!/usr/bin/env bash
if [ "$1" = start ] && [ ! -f "$PROMPTLAB_ROOT/skip" ]; then
    echo backup > "$PROMPTLAB_ROOT/backups/prompt-practice-$$.sqlite3"
fi
MOCK
cat > "$temp/curl" <<'MOCK'
#!/usr/bin/env bash
grep -q healthy "$PROMPTLAB_ROOT/current/prompt-practice.jar" && echo '{"status":"UP"}'
MOCK
printf '#!/bin/sh\nexit 0\n' > "$temp/chown"
chmod 700 "$SYSTEMCTL" "$temp/curl" "$temp/chown"
if [ "$(uname)" = Darwin ]; then
    # BSD mv lacks the Linux -T option used to replace the symlink atomically.
    cat > "$temp/mv" <<'MOCK'
#!/usr/bin/env python3
import os, sys
assert sys.argv[1] == "-T"
os.replace(sys.argv[2], sys.argv[3])
MOCK
    chmod 700 "$temp/mv"
fi
first=20261219000001-abcdef1
second=20261219000002-abcdef2
bad=20261219000003-abcdef3
stale=20261219000004-abcdef4
publish() {
    local id=$1
    mkdir -p "$temp/bundles/$id/frontend"
    echo "$2" > "$temp/bundles/$id/prompt-practice.jar"
    echo "$id" > "$temp/bundles/$id/frontend/index.html"
    tar -czf "$temp/$id.tar.gz" -C "$temp/bundles" "$id"
    bash "$scripts/release.sh" "$temp/$id.tar.gz"
}
current_is() {
    test "$(cat "$PROMPTLAB_ROOT/current/frontend/index.html")" = "$1"
}
publish "$first" healthy
current_is "$first"
publish "$second" healthy
current_is "$second"
test -s "$(cat "$PROMPTLAB_ROOT/current/PRE_RELEASE_BACKUP")"
if publish "$bad" unavailable > "$temp/bad.log" 2>&1; then exit 1; fi
grep -q "Rolled back to $second (healthy)" "$temp/bad.log"
current_is "$second"
touch "$PROMPTLAB_ROOT/skip"
if publish "$stale" healthy > "$temp/stale.log" 2>&1; then exit 1; fi
grep -q 'No new backup found' "$temp/stale.log"
current_is "$second"
bash "$scripts/rollback.sh"
current_is "$first"
echo 'PASS fresh backup required, unhealthy deployment reversed, explicit rollback restored first version'

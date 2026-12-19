#!/usr/bin/env bash
# One-command release on the server (run as root):
#   release.sh /path/to/promptlab-<id>.tar.gz
# Steps: unpack -> pre-release backup -> switch symlink -> restart -> health check
#        -> on failure switch back to the previous release automatically.
set -euo pipefail
. "$(dirname "$(readlink -f "$0")")/common.sh"

# --- 1. Validate input and environment ----------------------------------------------------------
[ "$#" -eq 1 ] || die "Usage: release.sh BUNDLE.tar.gz"
BUNDLE=$(readlink -f "$1")
[ -f "$BUNDLE" ] || die "Bundle not found: $1"
grep -q "^PROMPTLAB_JAR=$CURRENT/prompt-practice.jar$" "$RUNTIME_ENV" \
    || die "$RUNTIME_ENV must set PROMPTLAB_JAR=$CURRENT/prompt-practice.jar"

ID=$(tar -tzf "$BUNDLE" | awk -F/ 'NR==1 {print $1}')
[[ "$ID" =~ ^[0-9]{14}-[0-9a-f]{7,40}(-dirty)?$ ]] || die "Unexpected bundle layout: $ID"
TARGET="$RELEASES/$ID"
[ ! -e "$TARGET" ] || die "Release $ID already exists"
PREVIOUS=$(current_release)

# --- 2. Unpack into releases/<id>, read-only for the service account -----------------------------
mkdir -p "$RELEASES"
tar -C "$RELEASES" -xzf "$BUNDLE"
[ -f "$TARGET/prompt-practice.jar" ] && [ -f "$TARGET/frontend/index.html" ] || die "Bundle is missing the JAR or frontend"
printf '%s\n' "${PREVIOUS:-}" > "$TARGET/PREVIOUS"
chown -R root:root "$TARGET"; chmod -R go-w "$TARGET"; chmod -R a+rX "$TARGET"
log "Unpacked $ID (previous: ${PREVIOUS:-none})"

# --- 3. Back up the database before anything changes (skipped on the very first release) ----------
if [ -n "$PREVIOUS" ]; then
    log "Pre-release backup via $BACKUP_SERVICE"
    BACKUP_DIR=$(env_value PROMPTLAB_BACKUP_DIRECTORY)
    [ -d "$BACKUP_DIR" ] || die "Backup directory is missing; nothing was switched"
    before=("$BACKUP_DIR"/prompt-practice-*.sqlite3)
    $SYSTEMCTL start "$BACKUP_SERVICE" || die "Pre-release backup failed; nothing was switched"
    LATEST=
    for candidate in "$BACKUP_DIR"/prompt-practice-*.sqlite3; do
        [ -s "$candidate" ] && [ -f "$candidate" ] && [ ! -L "$candidate" ] || continue
        for old in "${before[@]}"; do
            if [ "$candidate" = "$old" ]; then continue 2; fi
        done
        if [ -z "$LATEST" ] || [ "$candidate" -nt "$LATEST" ]; then LATEST=$candidate; fi
    done
    [ -n "$LATEST" ] || die "No new backup found; nothing was switched"
    printf '%s\n' "$LATEST" > "$TARGET/PRE_RELEASE_BACKUP"
    log "Backup: ${LATEST:-unknown}"
fi

# --- 4. Switch, restart and verify; fall back to the previous release on failure -------------------
switch_to "$TARGET"
log "Restarting $SERVICE on $ID"
$SYSTEMCTL restart "$SERVICE" || true
if wait_healthy; then
    log "Release $ID is healthy"
else
    log "Release $ID failed its health check"
    if [ -z "$PREVIOUS" ]; then die "No previous release to fall back to"; fi
    switch_to "$RELEASES/$PREVIOUS"
    $SYSTEMCTL restart "$SERVICE" || true
    if wait_healthy; then
        die "Rolled back to $PREVIOUS (healthy). If $ID ran a schema migration, see rollback.sh --with-db"
    fi
    die "Rollback to $PREVIOUS is ALSO unhealthy; run rollback.sh --with-db $PREVIOUS"
fi

# --- 5. Prune old releases ----------------------------------------------------------------------
# Keep the newest releases (plus whatever is current).
ls -1dt "$RELEASES"/*/ | tail -n +$((KEEP_RELEASES + 1)) | while read -r old; do
    [ "$(readlink -f "$old")" = "$(readlink -f "$CURRENT")" ] || { rm -rf "$old"; log "Pruned $(basename "$old")"; }
done

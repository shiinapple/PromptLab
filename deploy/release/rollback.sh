#!/usr/bin/env bash
# Roll back to an earlier release (run as root):
#   rollback.sh                 # back to the release recorded in current/PREVIOUS
#   rollback.sh ID              # back to a specific release under releases/
#   rollback.sh --with-db [ID]  # also restore the backup taken right before the current release
# --with-db discards writes made since that backup; the replaced database is kept aside.
set -euo pipefail
. "$(dirname "$(readlink -f "$0")")/common.sh"

# --- 1. Resolve the target release ---------------------------------------------------------------
WITH_DB=no
if [ "${1:-}" = "--with-db" ]; then WITH_DB=yes; shift; fi
NOW=$(current_release)
[ -n "$NOW" ] || die "No current release"
TO=${1:-$(cat "$RELEASES/$NOW/PREVIOUS" 2>/dev/null || true)}
[ -n "$TO" ] && [ -f "$RELEASES/$TO/prompt-practice.jar" ] || die "Target release not found: ${TO:-none}"
[ "$TO" != "$NOW" ] || die "$TO is already current"

# --- 2. Optional: verify the pre-release backup in isolation, then swap it in while stopped -------
if [ "$WITH_DB" = yes ]; then
    BACKUP=$(cat "$RELEASES/$NOW/PRE_RELEASE_BACKUP" 2>/dev/null || true)
    [ -n "$BACKUP" ] && [ -f "$BACKUP" ] || die "No pre-release backup recorded for $NOW"
    DB=$(env_value PROMPT_PRACTICE_DB_PATH)
    [ -n "$DB" ] || die "PROMPT_PRACTICE_DB_PATH missing from $RUNTIME_ENV"
    STAMP=$(date +%Y%m%d%H%M%S)
    ASIDE="$(dirname "$DB")/replaced-$STAMP"
    CHECK="$(dirname "$DB")/restore-$STAMP"
    log "Verifying $BACKUP"
    JAVA=${JAVA:-$(env_value JAVA)} "$RELEASES/$TO/deploy/sqlite/restore.sh" \
        "$RELEASES/$TO/prompt-practice.jar" "$BACKUP" "$CHECK" || die "Backup verification failed; nothing changed"
    $SYSTEMCTL stop "$SERVICE"
    mkdir -m 700 "$ASIDE"
    for f in "$DB" "$DB-wal" "$DB-shm"; do [ ! -e "$f" ] || mv "$f" "$ASIDE/"; done
    mv "$CHECK/prompt-practice.sqlite3" "$DB"
    rmdir "$CHECK"
    chown "$OWNER:$OWNER" "$DB" 2>/dev/null || true
    log "Database restored; previous files kept in $ASIDE"
fi

# --- 3. Switch code and verify --------------------------------------------------------------------
switch_to "$RELEASES/$TO"
$SYSTEMCTL restart "$SERVICE" || true
wait_healthy || die "Rolled back to $TO but it is not healthy"
log "Rolled back $NOW -> $TO"

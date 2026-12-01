# Shared settings for release.sh and rollback.sh. Override any value via environment for rehearsals.
PROMPTLAB_ROOT=${PROMPTLAB_ROOT:-/opt/promptlab}
RELEASES="$PROMPTLAB_ROOT/releases"
CURRENT="$PROMPTLAB_ROOT/current"
RUNTIME_ENV=${RUNTIME_ENV:-/etc/promptlab/runtime.env}
SERVICE=${SERVICE:-promptlab.service}
BACKUP_SERVICE=${BACKUP_SERVICE:-promptlab-backup.service}
SYSTEMCTL=${SYSTEMCTL:-systemctl}
HEALTH_URL=${HEALTH_URL:-http://127.0.0.1:18080/api/health}
HEALTH_TIMEOUT=${HEALTH_TIMEOUT:-90}
KEEP_RELEASES=${KEEP_RELEASES:-5}
OWNER=${OWNER:-promptlab}

log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*"; }
die() { log "ERROR: $*" >&2; exit 1; }

# Read one key from runtime.env without sourcing arbitrary shell.
env_value() { sed -n "s/^$1=//p" "$RUNTIME_ENV" | tail -n 1; }

wait_healthy() {
    local deadline=$((SECONDS + HEALTH_TIMEOUT))
    while [ "$SECONDS" -lt "$deadline" ]; do
        if curl -fsS --max-time 3 "$HEALTH_URL" 2>/dev/null | grep -q '"UP"'; then return 0; fi
        sleep 2
    done
    return 1
}

# Atomically repoint the "current" symlink.
switch_to() {
    ln -sfn "$1" "$CURRENT.next"
    mv -T "$CURRENT.next" "$CURRENT"
}

current_release() { [ -L "$CURRENT" ] && basename "$(readlink "$CURRENT")" || true; }

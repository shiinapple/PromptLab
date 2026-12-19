#!/usr/bin/env bash
# Exercise probe state transitions in a private directory without a network or service manager.
set -euo pipefail
probe="$(dirname "$0")/promptlab-check.sh"
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
export DATA_DIR="$temp" BACKUP_DIR="$temp" STATE_FILE="$temp/state" DISK_MAX_PERCENT=101
export PATH="$temp:$PATH" SYSTEMCTL=false JOURNALCTL=true HEALTH_URL=local:health
export ALERT_WEBHOOK_URL=local:webhook SITE_NAME=tests REPEAT_HOURS=6
cat > "$temp/curl" <<'MOCK'
#!/usr/bin/env bash
if [[ "$*" == *local:health* ]]; then
    echo '{"status":"UP"}'
elif [[ "$*" == *local:webhook* ]]; then
    echo "$*" >> "$DATA_DIR/deliveries"
    test ! -f "$DATA_DIR/offline"
else
    exit 1
fi
MOCK
chmod 700 "$temp/curl"
check_failure() {
    local result=0
    bash "$probe" >"$temp/output" 2>&1 || result=$?
    test "$result" = 1
    grep -q "$1" "$temp/output"
}
backup="$temp/prompt-practice-test.sqlite3"
touch "$backup"
bash "$probe"
touch -t 202001010000 "$backup"
touch "$temp/offline"
check_failure 'webhook delivery failed'
grep -q '^ok ' "$STATE_FILE"
mv "$temp/offline" "$temp/online"
check_failure '最新备份'
check_failure '最新备份'
test "$(wc -l < "$temp/deliveries")" -eq 2
touch "$temp/prompt-practice-new.sqlite3"
bash "$probe"
bash "$probe"
test "$(wc -l < "$temp/deliveries")" -eq 3
grep -q '恢复正常' "$temp/deliveries"
mkdir "$temp/replaced-test"
touch -t 202001010000 "$temp/replaced-test"
check_failure '换库临时副本'
test -d "$temp/replaced-test"
echo 'PASS backup age, retry, deduplication, recovery and retained copy warning'

export STATE_FILE="$temp/email-state" ALERT_EMAIL_TO=ops@example.org
check_failure 'configure only one alert channel'
unset ALERT_WEBHOOK_URL
cat > "$temp/python3" <<'MOCK'
#!/usr/bin/env bash
test "$1" = -I && test -f "$2" || exit 1
cat >> "$DATA_DIR/email"
test ! -f "$DATA_DIR/offline"
MOCK
chmod 700 "$temp/python3"
touch "$temp/offline"
check_failure 'email delivery failed'
mv "$temp/offline" "$temp/online"
check_failure '换库临时副本'
check_failure '换库临时副本'
touch "$temp/replaced-test"
bash "$probe"
bash "$probe"
test "$(grep -c '换库临时副本' "$temp/email")" = 2
test "$(grep -c '已恢复正常' "$temp/email")" = 1
echo 'PASS email retry, deduplication and recovery'

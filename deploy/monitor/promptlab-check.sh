#!/usr/bin/env bash
# PromptLab health probe, run every 5 minutes by promptlab-check.timer.
#
# Checks:  API health · disk usage · newest backup age · backup unit failure · ERROR lines in app logs
# Alerts:  POST to ALERT_WEBHOOK_URL when the set of problems changes, again every REPEAT_HOURS while
#          still failing, and once more on recovery. Without a webhook it only logs to the journal.
# Exit:    0 when healthy, 1 when any check fails (so `systemctl status promptlab-check` shows it).
#
# All settings come from the environment (see promptlab-check.env.example); defaults suit /opt/promptlab.
set -uo pipefail

HEALTH_URL=${HEALTH_URL:-http://127.0.0.1:18080/api/health}
DATA_DIR=${DATA_DIR:-/opt/promptlab/data}
BACKUP_DIR=${BACKUP_DIR:-/opt/promptlab/backups}
DISK_MAX_PERCENT=${DISK_MAX_PERCENT:-85}
BACKUP_MAX_AGE_HOURS=${BACKUP_MAX_AGE_HOURS:-26}
APP_UNIT=${APP_UNIT:-promptlab.service}
BACKUP_UNIT=${BACKUP_UNIT:-promptlab-backup.service}
LOG_WINDOW=${LOG_WINDOW:-6 min ago}          # slightly longer than the timer period so nothing slips
ERROR_PATTERN=${ERROR_PATTERN:-' ERROR '}     # Spring Boot's level column
STATE_FILE=${STATE_FILE:-/var/lib/promptlab-check/last}
REPEAT_HOURS=${REPEAT_HOURS:-6}
ALERT_WEBHOOK_URL=${ALERT_WEBHOOK_URL:-}
ALERT_FORMAT=${ALERT_FORMAT:-generic}         # generic | wecom | dingtalk | feishu
SITE_NAME=${SITE_NAME:-PromptLab $(hostname)}
SYSTEMCTL=${SYSTEMCTL:-systemctl}
JOURNALCTL=${JOURNALCTL:-journalctl}

problems=()
fail() { problems+=("$1"); }

# --- 1. API health -------------------------------------------------------------------------------
if ! curl -fsS --max-time 5 "$HEALTH_URL" 2>/dev/null | grep -q '"UP"'; then
    fail "健康检查失败：$HEALTH_URL"
fi

# --- 2. Disk usage of the volume holding the database --------------------------------------------
used=$(df -P "$DATA_DIR" 2>/dev/null | awk 'NR==2 {gsub("%", "", $5); print $5}')
if [ -z "$used" ]; then
    fail "无法读取磁盘用量：$DATA_DIR"
elif [ "$used" -ge "$DISK_MAX_PERCENT" ]; then
    fail "磁盘用量 ${used}%（阈值 ${DISK_MAX_PERCENT}%）"
fi

# --- 3. Newest backup must be recent -------------------------------------------------------------
newest=$(find "$BACKUP_DIR" -maxdepth 1 -name 'prompt-practice-*.sqlite3' -printf '%T@\n' 2>/dev/null | sort -n | tail -n 1)
if [ -z "$newest" ]; then
    fail "没有找到备份：$BACKUP_DIR"
else
    age_hours=$(( ($(date +%s) - ${newest%.*}) / 3600 ))
    [ "$age_hours" -lt "$BACKUP_MAX_AGE_HOURS" ] || fail "最新备份已有 ${age_hours} 小时（阈值 ${BACKUP_MAX_AGE_HOURS}）"
fi

# --- 4. Last backup run must not have failed -----------------------------------------------------
if $SYSTEMCTL is-failed --quiet "$BACKUP_UNIT" 2>/dev/null; then
    fail "备份任务失败：journalctl -u $BACKUP_UNIT"
fi

# --- 5. ERROR lines in the application log -------------------------------------------------------
errors=$($JOURNALCTL -u "$APP_UNIT" --since "$LOG_WINDOW" --no-pager -o cat 2>/dev/null | grep -c -- "$ERROR_PATTERN")
[ "${errors:-0}" -eq 0 ] || fail "最近一个检查周期内应用日志有 ${errors} 条 ERROR：journalctl -u $APP_UNIT"

# --- Alerting with de-duplication ----------------------------------------------------------------
send_alert() {
    local text="[$SITE_NAME] $1" body
    # JSON-escape backslashes, quotes and newlines.
    text=$(printf '%s' "$text" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | awk 'BEGIN{ORS="\\n"} {print}')
    case "$ALERT_FORMAT" in
        wecom|dingtalk) body="{\"msgtype\":\"text\",\"text\":{\"content\":\"$text\"}}" ;;
        feishu)         body="{\"msg_type\":\"text\",\"content\":{\"text\":\"$text\"}}" ;;
        *)              body="{\"text\":\"$text\"}" ;;
    esac
    [ -n "$ALERT_WEBHOOK_URL" ] || return 0
    curl -fsS --max-time 10 -H 'Content-Type: application/json' -d "$body" "$ALERT_WEBHOOK_URL" >/dev/null \
        || echo "promptlab-check: webhook delivery failed" >&2
}

summary=$(printf '%s\n' "${problems[@]+"${problems[@]}"}")
# Digits are dropped so "errors went from 3 to 5" or "backup is 27h → 28h old" do not re-alert.
signature=$(printf '%s' "$summary" | tr -d '0-9' | cksum | cut -d' ' -f1)
mkdir -p "$(dirname "$STATE_FILE")"
{ read -r last_signature last_sent < "$STATE_FILE"; } 2>/dev/null || { last_signature=ok; last_sent=0; }
now=$(date +%s)

if [ "${#problems[@]}" -eq 0 ]; then
    if [ "$last_signature" != ok ]; then send_alert "已恢复正常"; fi
    echo "ok 0" > "$STATE_FILE"
    echo "promptlab-check: ok"
    exit 0
fi

printf 'promptlab-check: %s\n' "${problems[@]}" >&2
if [ "$signature" != "$last_signature" ] || [ $((now - last_sent)) -ge $((REPEAT_HOURS * 3600)) ]; then
    send_alert "$summary"
    last_sent=$now
fi
echo "$signature $last_sent" > "$STATE_FILE"
exit 1

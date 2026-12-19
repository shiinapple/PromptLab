#!/usr/bin/env bash
# PromptLab health probe, run every 5 minutes by promptlab-check.timer.
#
# Checks:  API health · disk usage · newest backup age · backup unit failure · ERROR lines in app logs
# Alerts:  Email or webhook on state changes, repeated failures and recovery. Journal only by default.
# Exit:    0 when healthy, 1 when any check fails (so `systemctl status promptlab-check` shows it).
#
# All settings come from the environment (see check.env.example); defaults suit /opt/promptlab.
set -uo pipefail
# Keep SMTP credentials out of unrelated child processes such as curl and journalctl.
export -n SPRING_MAIL_PASSWORD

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
newest=
for backup in "$BACKUP_DIR"/prompt-practice-*.sqlite3; do
    [ -f "$backup" ] || continue
    if [ -z "$newest" ] || [ "$backup" -nt "$newest" ]; then newest=$backup; fi
done
if [ -z "$newest" ]; then
    fail "没有找到备份：$BACKUP_DIR"
else
    mtime=$(stat -c %Y "$newest" 2>/dev/null || stat -f %m "$newest") || exit 1
    age_hours=$(( ($(date +%s) - mtime) / 3600 ))
    [ "$age_hours" -lt "$BACKUP_MAX_AGE_HOURS" ] || fail "最新备份已有 ${age_hours} 小时（阈值 ${BACKUP_MAX_AGE_HOURS}）"
fi

# Flag retained rollback copies before the published 14-day limit. Never remove data in a probe.
if [ -d "$DATA_DIR" ] && find "$DATA_DIR" -maxdepth 1 -type d \( -name 'replaced-*' -o -name 'restore-*' \) \
        -mmin +18720 -print -quit 2>/dev/null | grep -q .; then
    fail "换库临时副本已超过 13 天，请在 14 天内核对并清理"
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
    if [ -n "${ALERT_EMAIL_TO:-}" ]; then
        if [ -n "$ALERT_WEBHOOK_URL" ]; then
            echo "promptlab-check: configure only one alert channel" >&2
            return 1
        fi
        if ! printf '%s\n' "$text" | SPRING_MAIL_PASSWORD="${SPRING_MAIL_PASSWORD:-}" python3 -I "$(dirname "$0")/send-alert.py"; then
            echo "promptlab-check: email delivery failed" >&2
            return 1
        fi
        return 0
    fi
    # JSON-escape backslashes, quotes and newlines.
    text=$(printf '%s' "$text" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | awk 'BEGIN{ORS="\\n"} {print}')
    case "$ALERT_FORMAT" in
        wecom|dingtalk) body="{\"msgtype\":\"text\",\"text\":{\"content\":\"$text\"}}" ;;
        feishu)         body="{\"msg_type\":\"text\",\"content\":{\"text\":\"$text\"}}" ;;
        *)              body="{\"text\":\"$text\"}" ;;
    esac
    [ -n "$ALERT_WEBHOOK_URL" ] || return 0
    if ! curl -fs --max-time 10 -H 'Content-Type: application/json' -d "$body" "$ALERT_WEBHOOK_URL" >/dev/null; then
        echo "promptlab-check: webhook delivery failed" >&2
        return 1
    fi
}

summary=$(printf '%s\n' "${problems[@]+"${problems[@]}"}")
# Digits are dropped so "errors went from 3 to 5" or "backup is 27h → 28h old" do not re-alert.
signature=$(printf '%s' "$summary" | tr -d '0-9' | cksum | cut -d' ' -f1)
mkdir -p "$(dirname "$STATE_FILE")"
{ read -r last_signature last_sent < "$STATE_FILE"; } 2>/dev/null || { last_signature=ok; last_sent=0; }
now=$(date +%s)

if [ "${#problems[@]}" -eq 0 ]; then
    if [ "$last_signature" != ok ]; then send_alert "已恢复正常" || exit 1; fi
    echo "ok 0" > "$STATE_FILE"
    echo "promptlab-check: ok"
    exit 0
fi

printf 'promptlab-check: %s\n' "${problems[@]}" >&2
if [ "$signature" != "$last_signature" ] || [ $((now - last_sent)) -ge $((REPEAT_HOURS * 3600)) ]; then
    send_alert "$summary" || exit 1
    last_sent=$now
fi
echo "$signature $last_sent" > "$STATE_FILE"
exit 1

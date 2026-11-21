#!/usr/bin/env bash
set -euo pipefail

# Optional Telegram notification helper for camera-app Software Factory.
# Reads TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID from environment or
# ~/.config/camera-app/telegram.env. Exits cleanly (0) if unconfigured.
#
# Usage:
#   ./scripts/notify-telegram.sh "Kurze Nachricht"
#   echo "Mehrzeilige Nachricht" | ./scripts/notify-telegram.sh

CONFIG_FILE="${CAMERA_APP_TELEGRAM_ENV:-${HOME}/.config/camera-app/telegram.env}"
if [[ -f "$CONFIG_FILE" ]]; then
  # shellcheck disable=SC1090
  source "$CONFIG_FILE"
fi

TOKEN="${TELEGRAM_BOT_TOKEN:-${CAMERA_APP_TELEGRAM_BOT_TOKEN:-}}"
CHAT_ID="${TELEGRAM_CHAT_ID:-${CAMERA_APP_TELEGRAM_CHAT_ID:-}}"

if [[ -z "$TOKEN" || -z "$CHAT_ID" ]]; then
  echo "[telegram] Not configured (missing TELEGRAM_BOT_TOKEN / TELEGRAM_CHAT_ID) — skipping."
  exit 0
fi

if [[ $# -gt 0 ]]; then
  MESSAGE="$*"
else
  MESSAGE="$(cat)"
fi

if [[ -z "$MESSAGE" ]]; then
  echo "[telegram] Empty message — skipping."
  exit 0
fi

# Telegram hard limit is 4096 chars per message
MESSAGE="${MESSAGE:0:4000}"

curl -fsS -X POST "https://api.telegram.org/bot${TOKEN}/sendMessage" \
  --data-urlencode "chat_id=${CHAT_ID}" \
  --data-urlencode "text=${MESSAGE}" \
  --data-urlencode "disable_web_page_preview=true" \
  >/dev/null

echo "[telegram] Notification sent."

#!/usr/bin/env python3
"""
Lightweight bidirectional Telegram bot bridge for camera-app Software Factory.

- Zero external dependencies (Python 3 stdlib only)
- Strictly locked to a single authorized TELEGRAM_CHAT_ID
- Instant read-only commands (/issues, /prs, /help) with 0 AI tokens
- Forwards free-text questions, issue discussions & feature requests to T3 Code
  via its official Webhook Scheduled Task (T3_WEBHOOK_URL) when configured.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import signal
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

RUNNING = True


def _handle_signal(signum: int, _frame: Any) -> None:
    global RUNNING
    print(f"[bot] Received signal {signum}, shutting down cleanly...", flush=True)
    RUNNING = False


def load_env_file(path: str) -> dict[str, str]:
    values: dict[str, str] = {}
    p = Path(path)
    if not p.is_file():
        return values
    for raw in p.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, val = line.split("=", 1)
        values[key.strip()] = val.strip().strip('"').strip("'")
    return values


def get_config() -> dict[str, str]:
    file_cfg = load_env_file(
        os.environ.get("CAMERA_APP_TELEGRAM_ENV", "/config/telegram.env")
    )
    merged = {**file_cfg, **{k: v for k, v in os.environ.items() if v != ""}}
    token = merged.get("TELEGRAM_BOT_TOKEN") or merged.get("CAMERA_APP_TELEGRAM_BOT_TOKEN") or ""
    chat_id = merged.get("TELEGRAM_CHAT_ID") or merged.get("CAMERA_APP_TELEGRAM_CHAT_ID") or ""
    if not token or not chat_id:
        raise SystemExit("[bot] ERROR: TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID are required.")
    return {
        "token": token,
        "chat_id": str(chat_id),
        "repo": merged.get("GITHUB_REPO", "falkloewert/camera-app"),
        "webhook_url": merged.get("T3_WEBHOOK_URL", ""),
        "webhook_secret": merged.get("T3_WEBHOOK_SECRET", ""),
        "state_file": merged.get("BOT_STATE_FILE", "/state/offset.json"),
    }


def is_authorized(update: dict[str, Any], allowed_chat_id: str) -> bool:
    msg = extract_message(update)
    if not msg:
        return False
    chat = msg.get("chat") or {}
    return str(chat.get("id", "")) == str(allowed_chat_id)


def extract_message(update: dict[str, Any]) -> dict[str, Any] | None:
    msg = update.get("message") or update.get("edited_message")
    return msg if isinstance(msg, dict) else None


def extract_text(msg: dict[str, Any]) -> str:
    text = msg.get("text") or msg.get("caption") or ""
    return text.strip()


def sign_payload(body: bytes, secret: str) -> str:
    digest = hmac.new(secret.encode("utf-8"), body, hashlib.sha256).hexdigest()
    return f"sha256={digest}"


def build_webhook_payload(msg: dict[str, Any], repo: str) -> dict[str, Any]:
    reply_msg = msg.get("reply_to_message") or {}
    sender = msg.get("from") or {}
    return {
        "source": "telegram",
        "repo": repo,
        "chat_id": str((msg.get("chat") or {}).get("id", "")),
        "message_id": msg.get("message_id"),
        "user": sender.get("first_name") or sender.get("username") or "Falk",
        "text": extract_text(msg),
        "reply_to_text": extract_text(reply_msg) if isinstance(reply_msg, dict) else "",
        "date": msg.get("date"),
    }


def tg_api(token: str, method: str, payload: dict[str, Any] | None = None, timeout: int = 40) -> dict[str, Any]:
    url = f"https://api.telegram.org/bot{token}/{method}"
    if payload is not None:
        data = urllib.parse.urlencode(payload).encode("utf-8")
        req = urllib.request.Request(url, data=data, method="POST")
    else:
        req = urllib.request.Request(url, method="GET")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def tg_send(token: str, chat_id: str, text: str) -> None:
    for i in range(0, len(text), 3900):
        chunk = text[i : i + 3900]
        tg_api(
            token,
            "sendMessage",
            {
                "chat_id": chat_id,
                "text": chunk,
                "disable_web_page_preview": "true",
            },
            timeout=20,
        )


def tg_react(token: str, chat_id: str, message_id: Any) -> None:
    """Silent receipt: a 👀 reaction instead of a confirmation message."""
    reaction = json.dumps([{"type": "emoji", "emoji": "👀"}])
    tg_api(token, "setMessageReaction", {"chat_id": chat_id, "message_id": message_id, "reaction": reaction}, timeout=20)


def github_get_json(url: str) -> Any:
    req = urllib.request.Request(
        url,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": "camera-app-telegram-bot",
        },
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def format_issues(repo: str) -> str:
    items = github_get_json(f"https://api.github.com/repos/{repo}/issues?state=open&per_page=20")
    issues = [it for it in items if "pull_request" not in it]
    if not issues:
        return f"📋 Keine offenen Issues in {repo}."
    lines = [f"📋 Offene Issues in {repo} ({len(issues)}):"]
    for it in issues[:12]:
        lines.append(f"• #{it['number']}: {it['title']}\n  {it['html_url']}")
    return "\n".join(lines)


def format_prs(repo: str) -> str:
    prs = github_get_json(f"https://api.github.com/repos/{repo}/pulls?state=open&per_page=10")
    if not prs:
        return f"🔀 Keine offenen Pull Requests in {repo}."
    lines = [f"🔀 Offene Pull Requests in {repo} ({len(prs)}):"]
    for pr in prs:
        lines.append(f"• #{pr['number']}: {pr['title']}\n  {pr['html_url']}")
    return "\n".join(lines)


def format_help(webhook_configured: bool) -> str:
    status = "🟢 Verbunden (freie Nachrichten starten direkt T3 Code)" if webhook_configured else (
        "🟡 Wartet auf T3_WEBHOOK_URL (Settings → T3 Connect / Scheduled Tasks)"
    )
    return (
        "📷 Falks Kamera Factory-Bot\n\n"
        f"T3-Code-Rückkanal: {status}\n\n"
        "Sofort-Befehle (0 KI-Tokens):\n"
        "• /issues — offene GitHub-Issues anzeigen\n"
        "• /prs — offene Pull Requests anzeigen\n"
        "• /help — diese Übersicht\n\n"
        "Freie Nachrichten (mit T3-Webhook):\n"
        "• Einfach schreiben, z. B. „Erklär mir Issue #6“, „Bau Feature X“ oder „Merge #12“.\n"
        "• Läuft über dein T3-Code-Abo (0 API-Kosten) und ist auch direkt in T3 Code sichtbar."
    )


def forward_to_t3_webhook(webhook_url: str, webhook_secret: str, payload: dict[str, Any]) -> tuple[bool, str]:
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if webhook_secret:
        headers["X-Signature-256"] = sign_payload(body, webhook_secret)
    req = urllib.request.Request(webhook_url, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return True, f"HTTP {resp.status}"
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")[:200]
        return False, f"HTTP {exc.code}: {detail}"
    except Exception as exc:  # noqa: BLE001
        return False, str(exc)


def handle_message(msg: dict[str, Any], cfg: dict[str, str]) -> str:
    text = extract_text(msg)
    if not text:
        return "ℹ️ Bitte Text (oder Foto mit Bildunterschrift) senden."

    cmd = text.split()[0].lower().split("@")[0]
    if cmd in ("/start", "/help"):
        return format_help(bool(cfg["webhook_url"]))
    if cmd == "/issues":
        return format_issues(cfg["repo"])
    if cmd == "/prs":
        return format_prs(cfg["repo"])

    if not cfg["webhook_url"]:
        return (
            "💬 Nachricht erhalten – aber der T3-Code-Webhook (`T3_WEBHOOK_URL`) ist noch nicht hinterlegt.\n\n"
            "Sobald T3 Connect / die Webhook-URL aus T3 Code → Settings → Scheduled Tasks "
            "(Task „Telegram-Eingang“) eingetragen ist, startet jede freie Nachricht hier automatisch "
            "einen echten T3-Code-Chat im Projekt `camera-app`.\n\n"
            "Bis dahin funktionieren `/issues`, `/prs` und `/help` schon sofort!"
        )

    payload = build_webhook_payload(msg, cfg["repo"])
    ok, info = forward_to_t3_webhook(cfg["webhook_url"], cfg["webhook_secret"], payload)
    if ok:
        return ""  # the agent answers itself; run_loop only marks the message with 👀
    return f"⚠️ Konnte T3-Code-Webhook gerade nicht erreichen ({info})."


def load_offset(state_file: str) -> int | None:
    p = Path(state_file)
    if not p.is_file():
        return None
    try:
        return int(json.loads(p.read_text(encoding="utf-8")).get("offset"))
    except Exception:  # noqa: BLE001
        return None


def save_offset(state_file: str, offset: int) -> None:
    p = Path(state_file)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps({"offset": offset}), encoding="utf-8")


def run_loop(cfg: dict[str, str]) -> None:
    token = cfg["token"]
    chat_id = cfg["chat_id"]
    state_file = cfg["state_file"]
    offset = load_offset(state_file)

    # First startup without persisted offset: advance past stale backlog so old /start isn't replayed
    if offset is None:
        try:
            initial = tg_api(token, "getUpdates", {"timeout": 0}, timeout=15)
            results = initial.get("result") or []
            offset = (results[-1]["update_id"] + 1) if results else 0
            save_offset(state_file, offset)
            print(f"[bot] Initialized offset at {offset} (skipped {len(results)} backlog update(s))", flush=True)
        except Exception as exc:  # noqa: BLE001
            print(f"[bot] Initial offset sync failed ({exc}), starting at 0", flush=True)
            offset = 0

    print(
        f"[bot] Listening for chat_id={chat_id} repo={cfg['repo']} "
        f"webhook={'configured' if cfg['webhook_url'] else 'unconfigured'}",
        flush=True,
    )

    backoff = 2
    while RUNNING:
        try:
            resp = tg_api(token, "getUpdates", {"timeout": 30, "offset": offset}, timeout=40)
            backoff = 2
            for update in resp.get("result") or []:
                offset = update["update_id"] + 1
                save_offset(state_file, offset)
                if not is_authorized(update, chat_id):
                    print(f"[bot] Ignored unauthorized update {update['update_id']}", flush=True)
                    continue
                msg = extract_message(update)
                if not msg:
                    continue
                try:
                    reply = handle_message(msg, cfg)
                    if reply:
                        tg_send(token, chat_id, reply)
                    else:
                        tg_react(token, chat_id, msg.get("message_id"))
                except Exception as exc:  # noqa: BLE001
                    print(f"[bot] Error handling message: {exc}", flush=True)
                    try:
                        tg_send(token, chat_id, f"⚠️ Fehler bei der Verarbeitung: {exc}")
                    except Exception:  # noqa: BLE001
                        pass
        except Exception as exc:  # noqa: BLE001
            if not RUNNING:
                break
            print(f"[bot] Poll error: {exc}; retrying in {backoff}s", flush=True)
            time.sleep(backoff)
            backoff = min(backoff * 2, 30)


def main() -> None:
    signal.signal(signal.SIGTERM, _handle_signal)
    signal.signal(signal.SIGINT, _handle_signal)
    cfg = get_config()
    run_loop(cfg)


if __name__ == "__main__":
    main()

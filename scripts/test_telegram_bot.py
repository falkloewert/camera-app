#!/usr/bin/env python3
"""Unit tests for scripts/telegram-bot.py (authorization, routing, signing)."""

import importlib.util
import unittest
from pathlib import Path
from unittest import mock

SPEC = importlib.util.spec_from_file_location(
    "telegram_bot",
    Path(__file__).resolve().parent / "telegram-bot.py",
)
bot = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(bot)


class TelegramBotTest(unittest.TestCase):
    def test_authorization_strictly_matches_allowed_chat_id(self) -> None:
        ok_update = {"update_id": 1, "message": {"chat": {"id": 12345}, "text": "hi"}}
        bad_update = {"update_id": 2, "message": {"chat": {"id": 99999}, "text": "hi"}}
        empty_update = {"update_id": 3}

        self.assertTrue(bot.is_authorized(ok_update, "12345"))
        self.assertFalse(bot.is_authorized(bad_update, "12345"))
        self.assertFalse(bot.is_authorized(empty_update, "12345"))

    def test_sign_payload_matches_hmac_sha256_format(self) -> None:
        sig = bot.sign_payload(b'{"hello":"world"}', "top-secret")
        self.assertTrue(sig.startswith("sha256="))
        self.assertEqual(len(sig), 7 + 64)

    def test_help_and_unconfigured_webhook_message(self) -> None:
        cfg = {
            "token": "t",
            "chat_id": "123",
            "repo": "falkloewert/camera-app",
            "webhook_url": "",
            "webhook_secret": "",
            "state_file": "/tmp/test-offset.json",
        }
        help_reply = bot.handle_message({"text": "/help", "chat": {"id": 123}}, cfg)
        self.assertIn("/issues", help_reply)
        self.assertIn("/prs", help_reply)

        free_reply = bot.handle_message({"text": "Bau mir Feature X", "chat": {"id": 123}}, cfg)
        self.assertIn("T3_WEBHOOK_URL", free_reply)

    def test_free_text_forwards_when_webhook_configured(self) -> None:
        cfg = {
            "token": "t",
            "chat_id": "123",
            "repo": "falkloewert/camera-app",
            "webhook_url": "https://example.invalid/webhook",
            "webhook_secret": "sec",
            "state_file": "/tmp/test-offset.json",
        }
        with mock.patch.object(bot, "forward_to_t3_webhook", return_value=(True, "HTTP 202")) as mocked:
            reply = bot.handle_message(
                {"text": "Erklaer mir Issue #6", "chat": {"id": 123}, "message_id": 42, "from": {"first_name": "Falk"}},
                cfg,
            )
            mocked.assert_called_once()
            self.assertIn("T3 Code", reply)


if __name__ == "__main__":
    unittest.main()

import base64
import copy
import hmac
import http.server
import json
import os
import socket
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.request import Request, urlopen

from server.mcp_events import (Events, EventError, Store, callback_target, canonical,
                               iso, signed_headers, webhook_post, EVENT_NAME)


SECRET = "whsec_" + base64.b64encode(b"a" * 32).decode()
SECRET_2 = "whsec_" + base64.b64encode(b"b" * 32).decode()


class Receiver:
    def __init__(self):
        self.calls = []
        self.status = 200

    def __call__(self, url, body, headers, hosts=()):
        self.calls.append((url, body, headers))
        event = json.loads(body)
        if event.get("type") == "verification":
            return self.status, canonical({"challenge": event["challenge"]}).encode()
        return self.status, b"{}"


class EventsTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.store = Store(str(Path(self.directory.name) / "events.sqlite"))
        self.store.migrate()
        self.receiver = Receiver()
        self.events = Events(self.store, "owner", transport=self.receiver)
        self.params = {"name": EVENT_NAME, "arguments": {"device_id": "android-phone", "include_tests": True},
                       "delivery": {"mode": "webhook", "url": "https://receiver.example/callback", "secret": SECRET}}

    def tearDown(self):
        self.events.close()
        self.directory.cleanup()

    def event(self, event_id="phone-1"):
        return {"id": event_id, "device_id": "android-phone", "created_at": iso(time.time()),
                "source": "phone", "type": "late_night_active_candidate", "action": "late_night_followup",
                "package_name": "com.android.chrome", "title": "private text stays off the callback",
                "metadata_json": {"late_night_stage": 2, "reminder_tone": "firm", "session_minutes": 30,
                                  "screen_text": "not for storage", "is_test": True}}

    def subscribe(self):
        return self.events.subscribe(self.params)

    def test_catalog_payload_is_data_and_has_filters(self):
        definition = self.events.catalog()["events"][0]
        self.assertEqual(definition["delivery"], ["webhook"])
        self.assertIn("event_types", definition["inputSchema"]["properties"])
        self.assertNotIn("text", definition["payloadSchema"]["properties"])

    def test_idempotent_subscription_and_canonical_arguments(self):
        first = self.subscribe()
        params = copy.deepcopy(self.params)
        params["arguments"] = {"include_tests": True, "event_types": [], "device_id": "android-phone"}
        second = self.events.subscribe(params)
        self.assertEqual(first["id"], second["id"])
        self.assertEqual(len(self.store.query("SELECT * FROM peeper_event_subscriptions")), 1)
        self.assertEqual(len(self.receiver.calls), 1)
        self.assertIsNone(first["cursor"])

    def test_failed_verification_never_activates(self):
        self.receiver.status = 302
        with self.assertRaises(EventError) as error:
            self.subscribe()
        self.assertEqual(error.exception.code, -32015)
        self.assertEqual(self.store.query("SELECT * FROM peeper_event_subscriptions"), [])

    def test_challenge_must_match(self):
        self.events.transport = lambda *_: (200, b'{"challenge":"wrong"}')
        with self.assertRaises(EventError):
            self.subscribe()

    def test_invalid_secret_filters_and_ttl_are_rejected(self):
        for secret in ("", "abc", "whsec_@@", "whsec_" + base64.b64encode(b"a" * 23).decode()):
            params = copy.deepcopy(self.params)
            params["delivery"]["secret"] = secret
            with self.assertRaises(EventError):
                self.events.subscribe(params)
        for ttl in (0, -1, True, "100", float("nan"), float("inf")):
            with self.assertRaises(EventError):
                self.events.subscribe({**self.params, "ttlMs": ttl})
        for args in ({"device_id": "other"}, {"device_id": "android-phone", "unknown": 1},
                     {"device_id": "android-phone", "event_types": "all"}):
            with self.assertRaises(EventError):
                self.events.subscribe({**self.params, "arguments": args})

    def test_queue_precedes_callback_and_contains_full_transport_fields(self):
        self.subscribe()
        self.assertTrue(self.events.enqueue(self.event()))
        self.assertEqual(len(self.receiver.calls), 1)
        row = self.store.query("SELECT * FROM doorbell_events")[0]
        self.assertEqual(row["source_transport"], "mcp")
        self.assertEqual(row["status"], "pending")
        self.assertEqual(row["late_night_stage"], "2")
        self.assertNotIn("screen_text", row["payload_json"])
        self.assertTrue(self.events.deliver_once())
        _, body, headers = self.receiver.calls[-1]
        data = json.loads(body)
        self.assertEqual(data["data"]["event_id"], row["event_id"])
        self.assertEqual(data["eventId"], headers["webhook-id"])
        self.assertEqual(data["data"]["is_test"], True)
        self.assertNotIn(b"private text", body)
        signed = headers["webhook-id"].encode() + b"." + headers["webhook-timestamp"].encode() + b"." + body
        expected = base64.b64encode(hmac.digest(b"a" * 32, signed, "sha256")).decode()
        self.assertEqual(headers["webhook-signature"], "v1," + expected)

    def test_duplicate_ingress_and_callback_do_not_duplicate_consumption(self):
        self.subscribe()
        event = self.event()
        self.events.enqueue(event)
        self.events.enqueue(event)
        self.assertEqual(len(self.store.query("SELECT * FROM doorbell_events")), 1)
        self.assertEqual(len(self.store.query("SELECT * FROM peeper_event_deliveries")), 1)
        self.events.deliver_once()
        self.assertFalse(self.events.deliver_once())
        self.assertEqual(len(self.receiver.calls), 2)

    def test_legacy_and_native_event_id_share_one_queue_row(self):
        self.subscribe()
        self.store.query("""INSERT INTO doorbell_events(channel_id,message_ts,slack_event_id,event_id,event_type,expires_at)
            VALUES('slack','123.456','slack-envelope','phone-1','late_night_active_candidate',?)""", (int(time.time()) + 900,))
        self.events.enqueue(self.event())
        rows = self.store.query("SELECT * FROM doorbell_events")
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["channel_id"], "slack")
        self.assertTrue(rows[0]["payload_json"])
        self.store.query("UPDATE doorbell_events SET status='sent',notification_attempted_at=1")
        self.events.enqueue(self.event())
        self.assertEqual(self.store.query("SELECT status FROM doorbell_events")[0]["status"], "sent")

    def test_atomic_notification_qualification_handles_two_consumers(self):
        self.events.enqueue(self.event())
        claimed = []
        sql = """UPDATE doorbell_events SET status='processing',lease_token=?
            WHERE event_id='phone-1' AND status='pending' AND notification_attempted_at IS NULL RETURNING event_id"""
        threads = [threading.Thread(target=lambda token=token: claimed.extend(self.store.query(sql, (token,)))) for token in ("one", "two")]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertEqual(len(claimed), 1)

    def test_pending_callback_and_subscription_survive_restart(self):
        sub_id = self.subscribe()["id"]
        self.events.enqueue(self.event())
        restarted = Events(Store(self.store.path), "owner", transport=self.receiver)
        restarted.store.migrate()
        self.assertEqual(restarted.subscribe(self.params)["id"], sub_id)
        self.assertTrue(restarted.deliver_once())

    def test_retry_preserves_event_id_and_refreshes_signature(self):
        self.subscribe()
        self.events.enqueue(self.event())
        self.receiver.status = 503
        self.events.deliver_once()
        first = self.receiver.calls[-1]
        self.store.query("UPDATE peeper_event_deliveries SET next_at=0")
        self.receiver.status = 200
        with patch("server.mcp_events.time.time", return_value=time.time() + 5):
            self.events.deliver_once()
        second = self.receiver.calls[-1]
        self.assertEqual(first[1], second[1])
        self.assertEqual(first[2]["webhook-id"], second[2]["webhook-id"])
        self.assertNotEqual(first[2]["webhook-signature"], second[2]["webhook-signature"])

    def test_permanent_errors_are_not_retried(self):
        self.subscribe()
        for index, status in enumerate((410, 413, 400)):
            self.store.query("UPDATE peeper_event_subscriptions SET active=1,secret=?", (SECRET,))
            self.events.enqueue(self.event(str(index)))
            self.receiver.status = status
            self.events.deliver_once()
            self.assertEqual(self.store.query("SELECT status FROM peeper_event_deliveries WHERE event_id=?", (str(index),))[0]["status"], "failed")

    def test_expired_event_is_not_queued_or_delivered(self):
        self.subscribe()
        event = self.event()
        event["metadata_json"]["expires_at_ms"] = 1
        self.assertFalse(self.events.enqueue(event))
        event = self.event()
        self.events.enqueue(event)
        with patch("server.mcp_events.time.time", return_value=time.time() + 1000):
            self.assertFalse(self.events.deliver_once())
        self.assertEqual(len(self.receiver.calls), 1)
        self.assertEqual(self.store.query("SELECT status FROM doorbell_events")[0]["status"], "expired")

    def test_server_side_filters_and_feedback_loop_guard(self):
        self.params["arguments"]["event_types"] = ["morning_return_candidate"]
        self.subscribe()
        self.events.enqueue(self.event())
        self.assertEqual(self.store.query("SELECT * FROM peeper_event_deliveries"), [])
        for change in ({"source": "companion"}, {"package_name": "com.android.systemui"},
                       {"package_name": "com.openai.chatgpt", "type": "app_open", "action": "foreground_changed"}, {"device_id": "someone-else"}):
            event = self.event()
            event.update(change)
            self.assertFalse(self.events.enqueue(event))

    def test_test_events_require_explicit_subscription(self):
        self.params["arguments"].pop("include_tests")
        self.subscribe()
        self.events.enqueue(self.event())
        self.assertEqual(self.store.query("SELECT * FROM peeper_event_deliveries"), [])

    def test_test_only_rollout_leaves_real_events_on_legacy_path(self):
        self.events.test_only = True
        event = self.event()
        event["metadata_json"]["is_test"] = False
        self.assertFalse(self.events.enqueue(event))
        self.assertEqual(self.store.query("SELECT * FROM doorbell_events"), [])

    def test_consumed_queue_event_does_not_send_a_late_wakeup(self):
        self.subscribe()
        self.events.enqueue(self.event())
        self.store.query("UPDATE doorbell_events SET status='silent'")
        self.assertFalse(self.events.deliver_once())
        self.assertEqual(len(self.receiver.calls), 1)

    def test_secret_rotation_signs_both_keys(self):
        self.subscribe()
        self.params["delivery"]["secret"] = SECRET_2
        self.subscribe()
        self.events.enqueue(self.event())
        self.events.deliver_once()
        self.assertEqual(len(self.receiver.calls[-1][2]["webhook-signature"].split(" ")), 2)

    def test_unsubscribe_is_idempotent_and_owner_scoped(self):
        self.subscribe()
        self.events.enqueue(self.event())
        other = Events(self.store, "other-owner", transport=self.receiver)
        other.unsubscribe(self.params)
        self.assertEqual(self.store.query("SELECT active FROM peeper_event_subscriptions")[0]["active"], 1)
        self.events.unsubscribe(self.params)
        self.events.unsubscribe(self.params)
        self.assertFalse(self.events.deliver_once())

    def test_expired_subscription_gets_verified_again(self):
        self.subscribe()
        self.store.query("UPDATE peeper_event_subscriptions SET expires_at=0")
        self.subscribe()
        self.assertEqual(len(self.receiver.calls), 2)

    def test_no_implicit_ephemeral_storage(self):
        with patch.dict(os.environ, {"MCP_EVENTS_ENABLED": "1", "MCP_EVENTS_SQLITE_PATH": "",
                                    "MCP_EVENTS_D1_API_TOKEN": ""}):
            with self.assertRaises(ValueError):
                Events.from_env(Path(self.directory.name), "token")

    def test_oauth_code_is_consumed_once_across_instances(self):
        code_id = "a" * 64
        expiry = int(time.time()) + 120
        self.assertTrue(self.events.consume_oauth_code(code_id, expiry))
        restarted = Events(Store(self.store.path), "owner")
        self.assertFalse(restarted.consume_oauth_code(code_id, expiry))
        self.assertFalse(self.events.consume_oauth_code("bad", expiry))
        self.assertFalse(self.events.consume_oauth_code("b" * 64, int(time.time()) - 1))

    def test_transaction_rolls_back_if_outbox_cannot_be_written(self):
        self.subscribe()
        self.store.query("DROP TABLE peeper_event_deliveries")
        with self.assertRaises(Exception):
            self.events.enqueue(self.event())
        self.assertEqual(self.store.query("SELECT * FROM doorbell_events"), [])


class CallbackSafetyTests(unittest.TestCase):
    def test_private_mixed_and_rebinding_dns_is_blocked(self):
        public = (socket.AF_INET, socket.SOCK_STREAM, 6, "", ("8.8.8.8", 443))
        private = (socket.AF_INET, socket.SOCK_STREAM, 6, "", ("127.0.0.1", 443))
        with patch("server.mcp_events.socket.getaddrinfo", return_value=[public]):
            self.assertEqual(callback_target("https://receiver.example/hook")[1], "receiver.example")
        for addresses in ([private], [public, private]):
            with patch("server.mcp_events.socket.getaddrinfo", return_value=addresses), self.assertRaises(EventError):
                webhook_post("https://receiver.example/hook", b"{}", {})

    def test_url_rules_and_host_allowlist(self):
        for url in ("http://receiver.example", "https://user:pass@receiver.example", "https://receiver.example/#fragment",
                    "https://receiver.example:8443/hook", "https://receiver.example/\nhook"):
            with self.assertRaises(EventError):
                callback_target(url)
        with self.assertRaises(EventError):
            callback_target("https://receiver.example", ["other.example"])

    def test_signature_tampering_is_detectable(self):
        headers = signed_headers({"id": "sub_test", "secret": SECRET}, "event", b'{"ok":true}', 100)
        altered = base64.b64encode(hmac.digest(b"a" * 32, b'event.100.{"ok":false}', "sha256")).decode()
        self.assertNotEqual(headers["webhook-signature"], "v1," + altered)


class BackendHTTPTests(unittest.TestCase):
    def test_native_test_event_bypasses_slack_and_can_be_consumed_silently(self):
        from server import linjian_server
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {
            "LINJIAN_DATA_DIR": directory, "LINJIAN_TOKEN": "test-only-backend-token",
            "MCP_EVENTS_ENABLED": "false", "SLACK_WEBHOOK_URL": "https://hooks.slack.test/unreachable",
        }), patch.object(linjian_server, "post_slack_event") as slack:
            state = linjian_server.State()
            store = Store(str(Path(directory) / "events.sqlite"))
            store.migrate()
            receiver = Receiver()
            state.mcp_events = Events(store, "owner", transport=receiver, test_only=True)
            handler = type("TestHandler", (linjian_server.Handler,), {"state": state, "log_message": lambda *_: None})
            server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            def post(path, data):
                request = Request(f"http://127.0.0.1:{server.server_port}" + path, data=canonical(data).encode(),
                                  headers={"X-Auth-Token": state.token, "Content-Type": "application/json"})
                with urlopen(request) as response:
                    return json.load(response)
            try:
                result = post("/api/mcp-events/rpc", {"jsonrpc": "2.0", "id": 1, "method": "events/subscribe", "params": {
                    "name": EVENT_NAME, "arguments": {"device_id": "android-phone", "include_tests": True},
                    "delivery": {"mode": "webhook", "url": "https://receiver.example/callback", "secret": SECRET}}})
                self.assertIn("result", result)
                event = {"id": "isolated-http-test", "device_id": "android-phone", "source": "phone", "type": "user_message",
                         "action": "mcp_events_test", "metadata_json": {"is_test": True}}
                self.assertTrue(post("/api/activity/events", event)["accepted"])
                self.assertTrue(post("/api/activity/events", event)["accepted"])
                slack.assert_not_called()
                self.assertTrue(state.mcp_events.deliver_once())
                envelope = json.loads(receiver.calls[-1][1])
                self.assertEqual(envelope["data"]["event_id"], "isolated-http-test")
                claimed = store.query("""UPDATE doorbell_events SET status='processing',lease_token='chat-test'
                    WHERE status='pending' AND expires_at>unixepoch() RETURNING *""")
                self.assertEqual(len(claimed), 1)
                self.assertEqual(claimed[0]["is_test"], 1)
                store.query("UPDATE doorbell_events SET status='silent',outcome='test' WHERE lease_token='chat-test'")
                self.assertEqual(store.query("SELECT notification_attempted_at FROM doorbell_events")[0]["notification_attempted_at"], None)
                self.assertFalse(state.mcp_events.deliver_once())
            finally:
                state.mcp_events.close()
                server.shutdown()
                server.server_close()
                thread.join()


if __name__ == "__main__":
    unittest.main()

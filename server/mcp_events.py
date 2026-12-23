"""Opt-in MCP Events, durable queueing, and signed webhook delivery.

No model, Slack, phone command, or companion decision is used by this module.
Production uses D1; SQLite is for tests or an explicitly persistent volume.
"""
from __future__ import annotations

import base64
import contextlib
import hashlib
import hmac
import http.client
import ipaddress
import json
import math
import os
import secrets
import socket
import sqlite3
import ssl
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import Request, urlopen

EVENT_NAME = "peeper.event.queued"
MAX_BODY = 262144
SCHEMA_PATH = Path(__file__).with_name("migrations") / "001_mcp_events.sql"
SAFE_METADATA = {"late_night_stage", "reminder_tone", "session_minutes", "expires_at_ms",
                 "aggregated", "from_package", "to_package", "transition_count", "window_seconds",
                 "knock_index", "plan_total", "requested_count", "planned_at", "actual_at",
                 "delay_minutes", "package_category", "correlation_id", "is_test"}


def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


def iso(seconds):
    return datetime.fromtimestamp(seconds, timezone.utc).isoformat().replace("+00:00", "Z")


class EventError(Exception):
    def __init__(self, code, message, reason=None):
        super().__init__(message)
        self.code, self.message, self.reason = code, message, reason

    def rpc(self):
        return {"code": self.code, "message": self.message,
                **({"data": {"reason": self.reason}} if self.reason else {})}


class Store:
    def __init__(self, sqlite_path=None, *, account_id="", database_id="", api_token="", gateway_url="", gateway_token=""):
        self.path = sqlite_path
        self.remote = not sqlite_path
        self.lock = threading.Lock()
        if self.remote:
            if gateway_url:
                parsed = urlsplit(gateway_url)
                if (parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password
                        or parsed.fragment or parsed.query or not gateway_token):
                    raise ValueError("Invalid MCP Events storage gateway configuration")
                self.url, self.token = gateway_url, gateway_token
                return
            import re
            if not re.fullmatch(r"[a-f0-9]{32}", account_id) or not re.fullmatch(r"[a-f0-9-]{36}", database_id) or not api_token:
                raise ValueError("MCP Events requires a D1 account, database, and scoped API token")
            self.url = f"https://api.cloudflare.com/client/v4/accounts/{account_id}/d1/database/{database_id}/query"
            self.token = api_token

    def batch(self, statements):
        if self.remote:
            body = {"batch": [{"sql": sql, "params": list(params)} for sql, params in statements]}
            req = Request(self.url, data=canonical(body).encode(), method="POST", headers={
                "Authorization": f"Bearer {self.token}", "Content-Type": "application/json",
                "User-Agent": "PalmWindow-MCP-Events/1.0"})
            with urlopen(req, timeout=10) as response:
                result = json.loads(response.read(2 * 1024 * 1024))
            if not result.get("success") or not all(r.get("success") for r in result.get("result", [])):
                raise RuntimeError("MCP Events D1 query failed")
            if len(result.get("result", [])) != len(statements):
                raise RuntimeError("MCP Events D1 returned an incomplete batch")
            return [r.get("results", []) for r in result["result"]]
        with self.lock, contextlib.closing(sqlite3.connect(self.path, timeout=10)) as db, db:
            db.row_factory = sqlite3.Row
            return [[dict(r) for r in db.execute(sql, params).fetchall()] for sql, params in statements]

    def query(self, sql, params=()):
        return self.batch([(sql, params)])[0]

    def migrate(self):
        # Fail closed if historical duplicate IDs require an operator's review.
        # Existing rows, states, leases, and notification timestamps are retained.
        statements = [s.strip() for path in sorted(SCHEMA_PATH.parent.glob("*.sql"))
                      for s in path.read_text().split(";") if s.strip()]
        self.batch([(s, ()) for s in statements])
        columns = {r["name"] for r in self.query("PRAGMA table_info(doorbell_events)")}
        for name in ("source_transport", "device_id", "payload_json"):
            if name not in columns:
                self.query(f"ALTER TABLE doorbell_events ADD COLUMN {name} TEXT")


def signing_key(secret):
    try:
        if not isinstance(secret, str) or not secret.startswith("whsec_"):
            raise ValueError()
        key = base64.b64decode(secret[6:], validate=True)
        if not 24 <= len(key) <= 64:
            raise ValueError()
        return key
    except Exception:
        raise EventError(-32602, "Invalid webhook signing secret") from None


def signed_headers(subscription, event_id, body, now=None):
    now = time.time() if now is None else now
    timestamp = str(int(now))
    keys = [subscription["secret"]]
    if subscription.get("old_secret") and subscription.get("rotate_until", 0) > now:
        keys.append(subscription["old_secret"])
    signed = f"{event_id}.{timestamp}.".encode() + body
    signatures = ["v1," + base64.b64encode(hmac.digest(signing_key(key), signed, "sha256")).decode() for key in keys]
    return {"Content-Type": "application/json", "webhook-id": event_id,
            "webhook-timestamp": timestamp, "webhook-signature": " ".join(signatures),
            "X-MCP-Subscription-Id": subscription["id"]}


def callback_target(url, allowed_hosts=()):
    try:
        target = urlsplit(url)
        if (target.scheme != "https" or not target.hostname or target.username is not None
                or target.password is not None or target.fragment or target.port not in (None, 443)
                or any(c.isspace() or ord(c) < 32 for c in url)):
            raise ValueError()
        hostname = target.hostname.encode("idna").decode("ascii")
        if allowed_hosts and hostname not in allowed_hosts:
            raise ValueError()
        addresses = socket.getaddrinfo(hostname, 443, type=socket.SOCK_STREAM)
        if not addresses or any(not ipaddress.ip_address(a[4][0]).is_global for a in addresses):
            raise ValueError()
        return target, hostname, addresses
    except Exception:
        raise EventError(-32015, "Invalid callback destination", "invalid_url") from None


class PinnedHTTPS(http.client.HTTPSConnection):
    def __init__(self, hostname, addresses):
        super().__init__(hostname, timeout=10, context=ssl.create_default_context())
        self.addresses = addresses

    def connect(self):
        # Connect only to a just-validated public IP; retain hostname verification.
        last_error = None
        for family, socktype, proto, _, address in self.addresses:
            sock = socket.socket(family, socktype, proto)
            sock.settimeout(self.timeout)
            try:
                sock.connect(address)
                self.sock = self._context.wrap_socket(sock, server_hostname=self.host)
                return
            except (OSError, ssl.SSLError) as exc:
                last_error = exc
                sock.close()
        raise last_error or OSError("No public callback address")


def webhook_post(url, body, headers, allowed_hosts=()):
    if len(body) > MAX_BODY:
        raise EventError(-32602, "Event exceeds 256 KiB")
    target, hostname, addresses = callback_target(url, allowed_hosts)
    connection = PinnedHTTPS(hostname, addresses)
    try:
        connection.request("POST", (target.path or "/") + ("?" + target.query if target.query else ""),
                           body=body, headers=headers)
        response = connection.getresponse()
        # No redirect handling and no unlimited callback response buffering.
        return response.status, response.read(8193)
    finally:
        connection.close()


class Events:
    def __init__(self, store, owner, *, device_id="android-phone", transport=webhook_post, allowed_hosts=()):
        self.store, self.owner, self.device_id = store, owner, device_id
        self.transport, self.allowed_hosts = transport, tuple(allowed_hosts)
        self.changed = threading.Event()
        self.stopped = threading.Event()

    @classmethod
    def from_env(cls, data_dir, token):
        if os.environ.get("MCP_EVENTS_ENABLED", "").lower() not in ("1", "true"):
            return None
        local = os.environ.get("MCP_EVENTS_SQLITE_PATH", "").strip()
        # An explicit path is required; Render's ephemeral data_dir is never selected implicitly.
        store = Store(local or None, account_id=os.environ.get("MCP_EVENTS_D1_ACCOUNT_ID", ""),
                      database_id=os.environ.get("MCP_EVENTS_D1_DATABASE_ID", ""),
                      api_token=os.environ.get("MCP_EVENTS_D1_API_TOKEN", ""),
                      gateway_url=os.environ.get("MCP_EVENTS_D1_GATEWAY_URL", ""),
                      gateway_token=os.environ.get("MCP_EVENTS_D1_GATEWAY_TOKEN", ""))
        store.migrate()
        owner = hashlib.sha256(token.encode()).hexdigest()
        instance = cls(store, owner, device_id=os.environ.get("LINJIAN_DEFAULT_DEVICE", "android-phone"),
                       allowed_hosts=filter(None, os.environ.get("MCP_EVENTS_CALLBACK_HOSTS", "").split(",")))
        threading.Thread(target=instance.run, name="mcp-event-outbox", daemon=True).start()
        return instance

    def catalog(self):
        return {"events": [{"name": EVENT_NAME,
                "description": "An admitted phone event or trusted autonomous activity opportunity is durably queued for the existing Chat doorbell. Filters are applied before signed delivery.",
                "delivery": ["webhook"],
                "inputSchema": {"type": "object", "properties": {
                    "device_id": {"type": "string", "enum": [self.device_id]},
                    "event_types": {"type": "array", "items": {"type": "string"}, "maxItems": 32},
                    "include_tests": {"type": "boolean", "default": False}},
                    "required": ["device_id"], "additionalProperties": False},
                "payloadSchema": {"type": "object", "properties": {
                    "event_id": {"type": "string"}, "device_id": {"type": "string"},
                    "event_type": {"type": "string"}, "action": {"type": "string"},
                    "occurred_at": {"type": "string"}, "expires_at": {"type": "integer"},
                    "is_test": {"type": "boolean"},
                    "appointment_id": {"type": "string"}, "revision": {"type": "integer"},
                    "notification_permission": {"type": "boolean", "const": False}},
                    "required": ["event_id", "device_id", "event_type", "action", "occurred_at", "expires_at", "is_test"],
                    "additionalProperties": False}}]}

    def identity(self, params):
        args, delivery = params.get("arguments"), params.get("delivery")
        if (params.get("name") != EVENT_NAME or not isinstance(args, dict) or not isinstance(delivery, dict)
                or delivery.get("mode") != "webhook" or not isinstance(delivery.get("url"), str)):
            raise EventError(-32602, "Invalid event name, arguments, or delivery")
        if set(args) - {"device_id", "event_types", "include_tests"} or args.get("device_id") != self.device_id:
            raise EventError(-32602, "Unauthorized device or unknown event argument")
        types = args.get("event_types", [])
        if (not isinstance(types, list) or len(types) > 32 or any(not isinstance(t, str) or not 1 <= len(t) <= 80 for t in types)
                or not isinstance(args.get("include_tests", False), bool)):
            raise EventError(-32602, "Invalid event filter")
        args = {"device_id": self.device_id, "event_types": sorted(set(types)), "include_tests": args.get("include_tests", False)}
        url = delivery["url"]
        digest = hashlib.sha256(canonical([self.owner, url, EVENT_NAME, args]).encode()).hexdigest()
        return "sub_" + digest[:48], args, url

    def subscribe(self, params):
        sub_id, args, url = self.identity(params)
        secret = params["delivery"].get("secret")
        signing_key(secret)
        ttl = params.get("ttlMs", 86400000)
        if ttl is not None and (isinstance(ttl, bool) or not isinstance(ttl, (int, float)) or not math.isfinite(ttl) or ttl <= 0):
            raise EventError(-32602, "Invalid subscription lifetime")
        now = time.time()
        # Finite grants also cover ttlMs:null; the host refreshes before this deadline.
        expiry = now + max(60, min((ttl if ttl is not None else 86400000) / 1000, 604800))
        existing = self.store.query("SELECT * FROM peeper_event_subscriptions WHERE id=? AND owner=?", (sub_id, self.owner))
        old = existing[0] if existing else {}
        subscription = {"id": sub_id, "secret": secret}
        verified_at = old.get("verified_at", 0)
        if not (old.get("secret") == secret and verified_at > now - 300 and old.get("expires_at", 0) > now and old.get("active")):
            challenge = secrets.token_urlsafe(32)
            body = canonical({"type": "verification", "challenge": challenge}).encode()
            try:
                status, raw = self.transport(url, body, signed_headers(subscription, "verify_" + secrets.token_hex(16), body), self.allowed_hosts)
                answer = json.loads(raw)
                if (not 200 <= status < 300 or not isinstance(answer, dict)
                        or not isinstance(answer.get("challenge"), str)
                        or not hmac.compare_digest(answer["challenge"], challenge)):
                    raise ValueError()
            except EventError:
                raise
            except (TimeoutError, socket.timeout):
                raise EventError(-32015, "Callback verification timed out", "timeout") from None
            except Exception:
                raise EventError(-32015, "Callback verification failed", "challenge_failed") from None
            verified_at = now
        old_secret = old.get("secret") if old.get("secret") != secret and old.get("active") and old.get("expires_at", 0) > now else None
        self.store.query("""INSERT INTO peeper_event_subscriptions
            (id,owner,arguments,url,secret,old_secret,rotate_until,expires_at,verified_at,active)
            VALUES(?,?,?,?,?,?,?,?,?,1) ON CONFLICT(id) DO UPDATE SET secret=excluded.secret,
            old_secret=excluded.old_secret,rotate_until=excluded.rotate_until,expires_at=excluded.expires_at,
            verified_at=excluded.verified_at,active=1""",
            (sub_id, self.owner, canonical(args), url, secret, old_secret, now + 300 if old_secret else 0, expiry, verified_at))
        self.changed.set()
        return {"id": sub_id, "refreshBefore": iso(expiry), "cursor": None, "truncated": False}

    def unsubscribe(self, params):
        sub_id, _, _ = self.identity(params)
        self.store.batch([
            ("UPDATE peeper_event_subscriptions SET active=0,secret='',old_secret=NULL WHERE id=? AND owner=?", (sub_id, self.owner)),
            ("UPDATE peeper_event_deliveries SET status='cancelled' WHERE subscription_id=? AND status='pending'", (sub_id,))])
        self.changed.set()
        return {}

    def rpc(self, method, params):
        if not isinstance(params, dict):
            raise EventError(-32602, "Invalid event parameters")
        if method == "events/list":
            return self.catalog()
        if method == "events/subscribe":
            return self.subscribe(params)
        if method == "events/unsubscribe":
            return self.unsubscribe(params)
        raise EventError(-32601, "Method not found")

    def consume_oauth_code(self, code_id, expires_at):
        import re
        if not re.fullmatch(r"[a-f0-9]{64}", str(code_id)) or not isinstance(expires_at, int) or not time.time() < expires_at <= time.time() + 180:
            return False
        rows = self.store.batch([
            ("DELETE FROM peeper_oauth_used_codes WHERE expires_at<?", (int(time.time()),)),
            ("INSERT INTO peeper_oauth_used_codes(id,expires_at) VALUES(?,?) ON CONFLICT DO NOTHING RETURNING id", (code_id, expires_at))])
        return bool(rows[1])

    def enqueue(self, event):
        try:
            from .event_policy import admit_event
        except ImportError:
            from event_policy import admit_event
        if event.get("source") != "phone" or event.get("device_id") != self.device_id or not admit_event(event)[0]:
            return False
        metadata = event.get("metadata_json") or {}
        metadata = metadata if isinstance(metadata, dict) else {}
        seconds = metadata.get("session_seconds")
        if event.get("type") == "long_app_session_candidate" and type(seconds) is int and seconds > 0:
            metadata = dict(metadata, session_minutes=seconds // 60)
        if metadata.get("local_only"):
            return False
        now = time.time()
        try:
            occurred = datetime.fromisoformat(event["created_at"].replace("Z", "+00:00"))
            if occurred.tzinfo is None:
                return False
            occurred = occurred.timestamp()
            expiry = int(min(occurred + 900, float(metadata.get("expires_at_ms") or (occurred + 900) * 1000) / 1000))
            if expiry <= now or occurred > now + 60:
                return False
        except (ValueError, TypeError, KeyError, OverflowError):
            return False
        event_id = str(event.get("id") or "")
        if not event_id or len(event_id) > 100:
            return False
        test = metadata.get("is_test") is True
        payload = {k: event.get(k, "") for k in ("id", "device_id", "created_at", "source", "type", "action", "app_name", "package_name")}
        payload["metadata_json"] = {k: v for k, v in metadata.items() if k in SAFE_METADATA}
        data = {"event_id": event_id, "device_id": self.device_id, "event_type": str(event.get("type") or ""),
                "action": str(event.get("action") or ""), "occurred_at": iso(occurred), "expires_at": expiry, "is_test": test}
        envelope = canonical({"eventId": "peeper_" + event_id, "name": EVENT_NAME, "timestamp": iso(occurred), "data": data, "cursor": None})
        if len(envelope.encode()) > MAX_BODY or len(canonical(payload).encode()) > MAX_BODY:
            return False
        return self._queue(event_id, data, payload, metadata, envelope, expiry, test, now, "mcp")

    def _queue(self, event_id, data, payload, metadata, envelope, expiry, test, now, source_transport):
        # The queue row, event payload and callback outbox are one transaction.
        # UNIQUE(event_id) deduplicates the native and legacy Slack producers.
        statements = [("""INSERT INTO doorbell_events
            (channel_id,message_ts,slack_event_id,event_id,event_type,action,late_night_stage,reminder_tone,
             session_minutes,occurred_at,expires_at,is_test,source_transport,device_id,payload_json)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING""",
            ("mcp:" + self.device_id, event_id, "peeper_" + event_id, event_id, data["event_type"], data["action"],
             metadata.get("late_night_stage"), metadata.get("reminder_tone"), metadata.get("session_minutes"),
             data["occurred_at"], expiry, int(test), source_transport, self.device_id, canonical(payload))),
            ("""UPDATE doorbell_events SET payload_json=COALESCE(payload_json,?),device_id=COALESCE(device_id,?)
                WHERE event_id=?""", (canonical(payload), self.device_id, event_id))]
        for sub in self.store.query("SELECT * FROM peeper_event_subscriptions WHERE owner=? AND active=1 AND expires_at>?", (self.owner, now)):
            args = json.loads(sub["arguments"])
            if test and not args["include_tests"]:
                continue
            if args["event_types"] and data["event_type"] not in args["event_types"]:
                continue
            statements.append(("""INSERT INTO peeper_event_deliveries(subscription_id,event_id,body,expires_at,next_at)
                SELECT ?,?,?,?,? WHERE EXISTS (SELECT 1 FROM doorbell_events WHERE event_id=?
                AND status IN ('pending','processing') AND notification_attempted_at IS NULL)
                ON CONFLICT DO NOTHING""", (sub["id"], event_id, envelope, expiry, now, event_id)))
        self.store.batch(statements)
        self.changed.set()
        return True

    def drain_activity_requests(self):
        """Trusted requests from the existing Pocket Worker binding; never notification grants."""
        import re
        now = int(time.time())
        requests = self.store.query("SELECT * FROM autonomy_wake_requests WHERE status='pending' ORDER BY occurred_at LIMIT 20")
        for request in requests:
            event_id = request['request_id']
            valid = (re.fullmatch(r'autonomy:[a-f0-9-]{36}:\d+', event_id or '')
                     and event_id == f"autonomy:{request['appointment_id']}:{request['revision']}"
                     and request['device_id'] == self.device_id
                     and request['occurred_at'] <= now + 60 and now < request['expires_at'] <= request['occurred_at'] + 900)
            if not valid:
                self.store.query("UPDATE autonomy_wake_requests SET status='rejected',error_code='invalid_or_expired' WHERE request_id=? AND status='pending'", (event_id,))
                continue
            data = {'event_id': event_id, 'device_id': self.device_id, 'event_type': 'autonomous_activity',
                    'action': 'activity_opportunity', 'occurred_at': iso(request['occurred_at']),
                    'expires_at': request['expires_at'], 'is_test': bool(request['is_test']),
                    'appointment_id': request['appointment_id'], 'revision': request['revision'],
                    'notification_permission': False}
            payload = {'id': event_id, 'source': 'autonomy', 'type': 'autonomous_activity',
                       'action': 'activity_opportunity', 'device_id': self.device_id,
                       'appointment_id': request['appointment_id'], 'revision': request['revision']}
            envelope = canonical({'eventId': 'peeper_' + event_id, 'name': EVENT_NAME,
                                  'timestamp': data['occurred_at'], 'data': data, 'cursor': None})
            self._queue(event_id, data, payload, {}, envelope, request['expires_at'], bool(request['is_test']), now, 'autonomy')
            self.store.query("UPDATE autonomy_wake_requests SET status='emitted',event_id=? WHERE request_id=? AND status='pending'", (event_id, event_id))
        return len(requests)

    def expire(self, now):
        self.store.batch([
            ("""UPDATE doorbell_events SET status='expired',completed_at=?,outcome='stale'
                WHERE status IN ('pending','processing') AND expires_at<=? AND notification_attempted_at IS NULL""", (int(now), now)),
            ("UPDATE peeper_event_deliveries SET status='expired' WHERE status='pending' AND expires_at<=?", (now,)),
            ("""UPDATE peeper_event_deliveries SET status='cancelled' WHERE status='pending' AND NOT EXISTS
                (SELECT 1 FROM doorbell_events q WHERE q.event_id=peeper_event_deliveries.event_id
                 AND q.status IN ('pending','processing') AND q.notification_attempted_at IS NULL)""", ()),
            ("UPDATE peeper_event_subscriptions SET active=0,secret='',old_secret=NULL WHERE expires_at<=? AND active=1", (now,)),
            ("UPDATE peeper_event_subscriptions SET old_secret=NULL WHERE rotate_until<=? AND old_secret IS NOT NULL", (now,))])

    def deliver_once(self):
        now = time.time()
        self.expire(now)
        lease = secrets.token_hex(16)
        # Durable lease supports concurrent workers and process restarts.
        rows = self.store.query("""UPDATE peeper_event_deliveries SET lease_token=?,lease_until=?
            WHERE rowid IN (SELECT d.rowid FROM peeper_event_deliveries d
            JOIN peeper_event_subscriptions s ON s.id=d.subscription_id
            WHERE d.status='pending' AND d.next_at<=? AND d.expires_at>?
            AND (d.lease_until IS NULL OR d.lease_until<=?) AND s.active=1 AND s.owner=? AND s.expires_at>?
            ORDER BY d.next_at LIMIT 1) RETURNING *""", (lease, now + 30, now, now, now, self.owner, now))
        if not rows:
            return False
        row = rows[0]
        subs = self.store.query("SELECT * FROM peeper_event_subscriptions WHERE id=? AND owner=? AND active=1 AND expires_at>?",
                                (row["subscription_id"], self.owner, time.time()))
        if not subs:
            return True
        sub = subs[0]
        status, reason, permanent_error = 0, "network_error", False
        try:
            body = row["body"].encode()
            envelope = json.loads(row["body"])
            status, _ = self.transport(sub["url"], body, signed_headers(sub, envelope["eventId"], body), self.allowed_hosts)
            reason = "http_" + str(status)
        except EventError as exc:
            reason, permanent_error = exc.reason or "invalid_callback", True
        except Exception as exc:
            reason = "callback_" + type(exc).__name__
        attempts = row["attempts"] + 1
        terminal = (permanent_error or 200 <= status < 300 or status in (410, 413) or (400 <= status < 500 and status not in (408, 429)) or attempts >= 8)
        outcome = "delivered" if 200 <= status < 300 else ("failed" if terminal else "pending")
        statements = [("""UPDATE peeper_event_deliveries SET status=?,attempts=?,next_at=?,lease_token=NULL,
            lease_until=NULL,last_result=? WHERE subscription_id=? AND event_id=? AND lease_token=?""",
            (outcome, attempts, time.time() + min(120, 2 ** attempts), reason, sub["id"], row["event_id"], lease))]
        if status == 410:
            statements.append(("UPDATE peeper_event_subscriptions SET active=0,secret='',old_secret=NULL WHERE id=? AND owner=?", (sub["id"], self.owner)))
        self.store.batch(statements)
        return True

    def run(self):
        # Event-driven wait until the next durable retry/expiry; no polling task.
        while not self.stopped.is_set():
            self.changed.clear()
            try:
                self.drain_activity_requests()
                if self.deliver_once():
                    continue
                now = time.time()
                deadlines = self.store.query("""SELECT MIN(deadline) AS deadline FROM (
                    SELECT CASE WHEN d.lease_until>? THEN d.lease_until ELSE d.next_at END AS deadline
                    FROM peeper_event_deliveries d JOIN peeper_event_subscriptions s ON s.id=d.subscription_id
                    WHERE d.status='pending' AND s.active=1 AND s.owner=?
                    UNION ALL SELECT expires_at FROM peeper_event_subscriptions WHERE active=1 AND owner=?)""", (now, self.owner, self.owner))
                deadline = deadlines[0]["deadline"]
                delay = None if deadline is None else max(0.1, deadline - now)
            except Exception:
                # Only infrastructure failures cause a bounded background retry.
                delay = 30
            self.changed.wait(delay)

    def close(self):
        self.stopped.set()
        self.changed.set()

import json
import time
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from server.event_policy import admit_event
from server.mcp_events import Events, Store, iso


class CasualRandomTests(unittest.TestCase):
    def event(self):
        now = int(time.time() * 1000)
        return {
            "id": "random-daily-target-1", "source": "phone", "type": "casual_random_candidate",
            "device_id": "android-phone", "created_at": iso(time.time()),
            "action": "casual_random_knock", "package_name": "com.android.chrome",
            "metadata_json": {"knock_index": 1, "plan_total": 2, "requested_count": 3,
                              "planned_at": "2026-10-04T15:00:00+08:00", "actual_at": "2026-10-04T15:10:00+08:00",
                              "delay_minutes": 10, "package_category": "meaningful", "expires_at_ms": now + 10000},
        }

    def test_native_queue_preserves_random_context_and_rejects_expired_targets(self):
        with TemporaryDirectory() as directory:
            store = Store(str(Path(directory) / "events.sqlite"))
            store.migrate()
            events = Events(store, "owner")
            event = self.event()
            self.assertTrue(events.enqueue(event))
            self.assertTrue(events.enqueue(event))
            expired = self.event()
            expired["id"] = "expired-target"
            expired["metadata_json"]["expires_at_ms"] = 1
            self.assertFalse(events.enqueue(expired))
            [row] = store.query("SELECT * FROM doorbell_events")
            self.assertEqual(row["action"], "casual_random_knock")
            self.assertEqual(json.loads(row["payload_json"])["metadata_json"], event["metadata_json"])

    def test_chatgpt_and_system_apps_are_blocked(self):
        for pkg in ("com.openai.chatgpt", "com.android.systemui", "com.android.settings", "dev.linjian.peek"):
            event = self.event()
            event["package_name"] = pkg
            self.assertFalse(admit_event(event)[0])


if __name__ == "__main__":
    unittest.main()

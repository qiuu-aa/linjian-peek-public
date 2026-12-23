import json
import time
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from server.mcp_events import Events, Store, iso


class PhoneEventTests(unittest.TestCase):
    def test_old_phone_sends_seconds_but_random_knocks_are_retired(self):
        with TemporaryDirectory() as directory:
            store = Store(str(Path(directory) / "events.sqlite"))
            store.migrate()
            events = Events(store, "owner")
            event = dict(id="fixture", source="phone", device_id="android-phone",
                         created_at=iso(time.time()), package_name="example.game")
            self.assertFalse(events.enqueue(dict(event, type="casual_random_candidate", action="casual_random_knock")))
            self.assertTrue(events.enqueue(dict(event, type="long_app_session_candidate",
                                               action="session_threshold_crossed", metadata_json={"session_seconds":2700})))
            [row] = store.query("SELECT * FROM doorbell_events")
            self.assertEqual(json.loads(row["payload_json"])["metadata_json"]["session_minutes"],45)
            events.close()

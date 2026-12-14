"""Exercise production SQL through the exact storage permission boundary."""
import json
import tempfile
import time
import unittest
import uuid
from pathlib import Path
from server.chat_doorbell import Doorbell
from server.mcp_events import Store, Events, canonical
from server.tests.test_mcp_events import SECRET

MANIFEST = Path(__file__).resolve().parents[1] / 'mcp-events-storage' / 'queries.json'


class GuardedStore(Store):
    def batch(self, statements):
        allowed = set(json.loads(MANIFEST.read_text()))
        for sql, _ in statements:
            if ' '.join(sql.strip().split()) not in allowed:
                raise AssertionError('Production gateway would reject: ' + sql)
        return super().batch(statements)


class StoragePermissionTests(unittest.TestCase):
    def test_real_schema_native_activity_and_original_notification_flow_pass_exact_manifest(self):
        with tempfile.TemporaryDirectory() as directory:
            store = GuardedStore(str(Path(directory) / 'events.sqlite'))
            store.migrate()
            calls = []
            def transport(url, body, headers, hosts=()):
                event = json.loads(body)
                if event.get('type') == 'verification':
                    return 200, canonical({'challenge': event['challenge']}).encode()
                calls.append(event)
                return 200, b'{}'
            events = Events(store, 'owner', transport=transport)
            events.subscribe({'name': 'peeper.event.queued', 'arguments': {'device_id': 'android-phone'},
                              'delivery': {'mode': 'webhook', 'url': 'https://receiver.example/callback', 'secret': SECRET}})
            appointment = str(uuid.uuid4()); event_id = 'autonomy:' + appointment + ':0'; now = int(time.time())
            # Producer writes with the separate Pocket binding, not the Render SQL interface.
            Store.batch(store, [('INSERT INTO autonomy_wake_requests(request_id,appointment_id,revision,device_id,occurred_at,expires_at) VALUES(?,?,0,?,?,?)',
                                 (event_id, appointment, 'android-phone', now, now+900))])
            self.assertEqual(events.drain_activity_requests(), 1)
            self.assertTrue(events.deliver_once())
            self.assertEqual(calls[0]['data']['event_id'], event_id)
            commands = []
            doorbell = Doorbell(store, commands.append, draw=lambda: 999999)
            empty=doorbell.begin()
            self.assertTrue(empty['round_completed'])
            self.assertEqual(empty['activity_opportunities'][0]['event_id'],event_id)
            self.assertTrue(doorbell.receipt(empty['lease_token'])['rounds'][0]['business_success'])
            doorbell.free("hour:fixture","hourly_random",now,now+900)
            result = doorbell.begin()
            self.assertEqual(result['activity_opportunities'][0]['event_id'], event_id)
            self.assertFalse(doorbell.send(event_id, 'invalid', 'must not send')['ok'])
            free = next(e for e in result['events'] if e['source_transport'] == 'free')
            self.assertTrue(doorbell.send(free['event_id'], result['lease_token'], 'isolated queue fixture')['notification_queued'])
            self.assertEqual(len(commands), 1)
            self.assertTrue(doorbell.complete(result['lease_token'])['business_success'])
            events.close()

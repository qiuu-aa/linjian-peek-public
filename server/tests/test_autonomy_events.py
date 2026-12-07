"""Real durable native outbox path with an isolated callback transport, never a ChatGPT wake claim."""
import json
import time
import uuid
import unittest
from concurrent.futures import ThreadPoolExecutor
from server.tests import test_mcp_events as support
from server.chat_doorbell import Doorbell
from server.mcp_events import Events


class AutonomyEventsTests(unittest.TestCase):
    setUp = support.EventsTests.setUp
    tearDown = support.EventsTests.tearDown
    subscribe = support.EventsTests.subscribe
    event = support.EventsTests.event
    def request(self, test=False, expiry=None):
        appointment = str(uuid.uuid4())
        event = 'autonomy:' + appointment + ':0'
        now = int(time.time())
        self.store.query('''INSERT INTO autonomy_wake_requests
          (request_id,appointment_id,revision,device_id,occurred_at,expires_at,is_test)
          VALUES(?,?,0,'android-phone',?,?,?)''', (event, appointment, now, expiry or now + 900, int(test)))
        return event

    def test_activity_request_uses_same_signed_outbox_without_phone_claim_or_contact_permission(self):
        self.params['arguments']['include_tests'] = False
        self.subscribe()
        event = self.request()
        with ThreadPoolExecutor(2) as pool:
            list(pool.map(lambda _: self.events.drain_activity_requests(), range(2)))
        self.assertEqual(len(self.store.query('SELECT * FROM peeper_event_deliveries')), 1)
        self.assertTrue(self.events.deliver_once())
        callback = json.loads(self.receiver.calls[-1][1])
        self.assertEqual(callback['data']['event_type'], 'autonomous_activity')
        self.assertFalse(callback['data']['notification_permission'])
        self.assertEqual(callback['data']['event_id'], event)
        commands = []
        doorbell = Doorbell(self.store, commands.append, draw=lambda: 999999)
        claim = doorbell.begin()
        self.assertNotIn(event, [e['event_id'] for e in claim['events']])
        self.assertEqual(claim['activity_opportunities'][0]['event_id'], event)
        # Even a forged normal doorbell lease cannot turn this into a notification.
        self.store.query("UPDATE doorbell_events SET status='processing',lease_token='forged',lease_until=? WHERE event_id=?", (time.time()+600,event))
        self.assertFalse(doorbell.send(event, 'forged', 'isolated test, must never send')['ok'])
        self.assertEqual(commands, [])
        self.assertEqual(self.store.query('SELECT * FROM peeper_chat_messages'), [])

    def test_activity_restart_and_duplicate_drain_do_not_repeat_callback(self):
        self.subscribe()
        event = self.request()
        self.events.drain_activity_requests()
        restarted = Events(self.store, 'owner', transport=self.receiver)
        restarted.drain_activity_requests()
        self.assertTrue(restarted.deliver_once())
        restarted.drain_activity_requests()
        self.assertFalse(restarted.deliver_once())
        self.assertEqual(self.store.query('SELECT status FROM autonomy_wake_requests WHERE request_id=?',(event,))[0]['status'], 'emitted')
        self.assertEqual(len(self.receiver.calls), 2)  # verification + one callback
        restarted.close()

    def test_activity_expired_cancelled_and_test_requests_never_reach_real_subscription(self):
        self.params['arguments']['include_tests'] = False
        self.subscribe()
        self.request(test=True)
        expired = self.request(expiry=int(time.time())-1)
        cancelled = self.request()
        self.store.query("UPDATE autonomy_wake_requests SET status='rejected',error_code='cancelled' WHERE request_id=?",(cancelled,))
        self.events.drain_activity_requests()
        self.assertEqual(self.store.query('SELECT * FROM peeper_event_deliveries'), [])
        self.assertEqual(self.store.query('SELECT status FROM autonomy_wake_requests WHERE request_id=?',(expired,))[0]['status'],'rejected')

    def test_untrusted_phone_input_cannot_inject_activity_opportunity(self):
        event = self.event()
        event.update(source='autonomy', type='autonomous_activity', action='activity_opportunity')
        self.assertFalse(self.events.enqueue(event))
        self.assertEqual(self.store.query('SELECT * FROM doorbell_events'), [])

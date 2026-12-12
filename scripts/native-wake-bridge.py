"""Isolated Palm half of the cross-service wake contract test.
Receives the actual Pocket outbox row on stdin. No production subscription.
"""
import json
import sys
from unittest.mock import patch
from server.tests.test_mcp_events import EventsTests
from server.chat_doorbell import Doorbell

# Keep both halves on Pocket's simulated clock even outside Shanghai daytime.
row = json.load(sys.stdin)
clock = patch("server.mcp_events.time.time", return_value=row["occurred_at"])
now = clock.start()
fixture = EventsTests()
fixture.setUp()
try:
    fixture.params['arguments']['include_tests'] = False
    fixture.subscribe()
    fields = ['request_id', 'appointment_id', 'revision', 'device_id', 'occurred_at', 'expires_at', 'is_test']
    fixture.store.query('INSERT INTO autonomy_wake_requests (' + ','.join(fields) + ') VALUES (' + ','.join('?' for _ in fields) + ')', tuple(row[k] for k in fields))
    fixture.events.drain_activity_requests()
    assert fixture.events.deliver_once()
    callback = json.loads(fixture.receiver.calls[-1][1])
    assert callback['data']['notification_permission'] is False
    commands = []
    doorbell = Doorbell(fixture.store, commands.append, clock=now, draw=lambda: 999999)
    claimed = doorbell.begin()
    assert row['request_id'] not in [e['event_id'] for e in claimed['events']]
    assert any(e['event_id'] == row['request_id'] for e in claimed['activity_opportunities'])
    fixture.events.drain_activity_requests()
    assert not fixture.events.deliver_once()
    assert commands == []
    native = fixture.store.query('SELECT * FROM doorbell_events WHERE event_id=?', (row['request_id'],))[0]
    print(json.dumps({'callback': callback, 'native': native}))
finally:
    fixture.tearDown()
    clock.stop()

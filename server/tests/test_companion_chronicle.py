"""Private chronicle reads display only recorded phone acknowledgements."""
import http.client
import json
import tempfile
import threading
import time
import unittest
import uuid
from http.server import ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace

from server.chat_doorbell import Doorbell
from server.linjian_server import Handler
from server.mcp_events import Store
from server.tests.test_storage_manifest import GuardedStore


class CompanionChronicleTest(unittest.TestCase):
    def test_scoped_history_read_does_not_enqueue_or_infer_delivery(self):
        with tempfile.TemporaryDirectory() as directory:
            store = GuardedStore(str(Path(directory) / 'events.sqlite'))
            store.migrate()
            queued = []
            bell = Doorbell(store, queued.append, device='fixture-phone', draw=lambda: 999999)
            now = int(time.time())
            first = bell.free('chronicle:one','hourly_random',now,now+900)
            second = bell.free('chronicle:two','hourly_random',now,now+900)
            other = bell.free('chronicle:other','hourly_random',now,now+900)
            round_ = bell.begin()
            delivered = bell.send(first, round_['lease_token'], 'First line\nsecond line', 'morning')['command_id']
            pending, foreign = str(uuid.uuid4()), str(uuid.uuid4())
            Store.batch(store, [
                ("INSERT INTO peeper_chat_messages(event_id,command_id,message,reason,created_at,status) VALUES(?,?,?,?,?,'queued')",
                 (event, command, message, 'other', now))
                for event, command, message in [(second,pending,'No acknowledgement'),(other,foreign,'Different device')]
            ])
            bell.phone_report(delivered, True, 'heads_up_notification_sent')
            bell.phone_report(foreign, True, 'heads_up_notification_sent')
            Store.batch(store, [('UPDATE doorbell_events SET device_id=? WHERE event_id=?', ('other-device', other))])
            class IsolatedHandler(Handler):
                state = SimpleNamespace(token='isolated-test-token',chat_doorbell=bell)
                def log_message(self,*args): pass
            with ThreadingHTTPServer(('127.0.0.1',0),IsolatedHandler) as server:
                thread = threading.Thread(target=server.serve_forever,daemon=True)
                thread.start()
                def request(refs,token=None,query=''):
                    c=http.client.HTTPConnection(*server.server_address,timeout=2)
                    try:
                        c.request('POST','/api/companion/chronicle-messages'+query,
                                  body=json.dumps({'references':refs}),
                                  headers={'X-Auth-Token':token} if token else {})
                        r=c.getresponse()
                        self.assertEqual(r.getheader('Cache-Control'),'no-store')
                        return r.status,json.loads(r.read())
                    finally: c.close()
                try:
                    ref=lambda command,event: {'command_id':command,'contact_key':'peeper-doorbell:'+event}
                    self.assertEqual(request([ref(delivered,first)],query='?token=isolated-test-token')[0],403)
                    self.assertEqual(request(['not a command'],'isolated-test-token')[0],400)
                    self.assertEqual(request([ref(delivered,first),ref(pending,second),ref(foreign,other)],'isolated-test-token'),(
                        200, {'ok':True,'messages':[{'command_id':delivered,'message':'First line\nsecond line','reason':'free_chat'}]}))
                    bell.phone_report(pending, False, 'notification permission missing')
                    self.assertEqual(request([ref(pending,second),ref(delivered,second)],'isolated-test-token'),(200,{'ok':True,'messages':[]}))
                    self.assertEqual(len(queued),1)
                finally:
                    server.shutdown()
                    thread.join(timeout=2)

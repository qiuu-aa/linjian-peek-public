import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path
from server.chat_doorbell import Doorbell, TZ
from server.mcp_events import Store

class DoorbellTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.store=Store(str(Path(self.tmp.name)/'queue.sqlite')); self.store.migrate()
        self.now=datetime(2026,12,3,11,45,tzinfo=TZ).timestamp()
        self.commands=[]
        self.d=Doorbell(self.store,self.commands.append,clock=lambda:self.now)
    def tearDown(self): self.tmp.cleanup()
    def test_hourly_check_is_optional_and_deduplicated(self):
        self.d.plan(); self.d.plan()
        self.now+=3600; self.d.plan()
        self.assertEqual(len(self.store.query('SELECT * FROM doorbell_events')),2)
        self.assertEqual(self.commands,[])
    def test_concurrent_claim_and_send_once(self):
        with ThreadPoolExecutor(2) as pool: runs=list(pool.map(lambda _:self.d.begin(),range(2)))
        self.assertEqual(sum(len(r['events']) for r in runs),1)
        r=next(r for r in runs if r['events']);e=r['events'][0]
        with ThreadPoolExecutor(2) as pool: sends=list(pool.map(lambda _:self.d.send(e['event_id'],r['lease_token'],'想起你了，留句话。'),range(2)))
        self.assertEqual(len(self.commands),1)
        self.assertEqual(sum(x['notification_queued'] for x in sends),1)
        self.d.phone_report(self.commands[0]['id'],True,'notification posted')
        self.assertEqual(self.store.query('SELECT status FROM peeper_chat_messages')[0]['status'],'delivered')
    def test_free_can_be_silenced_and_wrong_lease_cannot_send(self):
        r=self.d.begin();e=r['events'][0]
        self.assertTrue(self.d.silent(e['event_id'],r['lease_token'],'not necessary')['ok'])
        self.assertFalse(self.d.send(e['event_id'],'wrong','hello')['ok'])
        self.assertEqual(self.commands,[])
    def test_expired_and_test_rows_cannot_send(self):
        r=self.d.begin();e=r['events'][0]
        self.store.query('UPDATE doorbell_events SET is_test=1 WHERE event_id=?',(e['event_id'],))
        self.assertFalse(self.d.send(e['event_id'],r['lease_token'],'no')['ok'])
        self.assertTrue(self.d.silent(e['event_id'],r['lease_token'],'test')['ok'])
        self.assertEqual(self.commands,[])
    def test_lease_expiry_and_recovery(self):
        r=self.d.begin();event=r['events'][0]['event_id'];self.now+=600
        self.assertFalse(self.d.send(event,r['lease_token'],'expired lease')['ok'])
        self.assertEqual(self.d.begin()['events'][0]['event_id'],event)
        self.assertFalse(self.d.send(event,r['lease_token'],'old lease')['ok'])
        self.assertEqual(self.commands,[])

    def test_morning_reserved_once_across_two_events(self):
        now=int(self.now)
        self.d.free('second','hourly_check',now,now+900)
        r=self.d.begin()
        def greet(event):
            return self.d.send(event['event_id'],r['lease_token'],'早安','morning')
        with ThreadPoolExecutor(2) as pool:
            results=list(pool.map(greet,r['events']))
        self.assertEqual(len(self.commands),1)
        self.assertEqual([x['reason'] for x in results if not x['notification_queued']],['morning_already_sent'])
        self.assertTrue(self.d.complete(r['lease_token'])['business_success'])

    def test_faults_consolidate_and_reset_on_recovery(self):
        self.assertFalse(self.d.fault()['alert_user']);self.assertFalse(self.d.fault()['alert_user'])
        self.assertTrue(self.d.fault()['alert_user']);self.assertFalse(self.d.fault()['alert_user'])
        r=self.d.begin();self.assertFalse(self.d.fault()['alert_user'])
        self.assertEqual(self.d.fault()['consecutive_failures'],5)
        self.assertFalse(self.d.rpc('chat_doorbell_complete',{'lease_token':r['lease_token']})['ok'])
        for e in r['events']:self.d.send(e['event_id'],r['lease_token'],'isolated recovery')
        self.assertTrue(self.d.rpc('chat_doorbell_complete',{'lease_token':r['lease_token']})['ok']);self.assertFalse(self.d.fault()['alert_user'])
    def test_activity_is_idempotent(self):
        a=self.d.rpc('chat_doorbell_activity',{'run_id':'activity-one'})
        b=self.d.rpc('chat_doorbell_activity',{'run_id':'activity-one'})
        self.assertEqual(a["event_id"],b["event_id"])
        self.assertTrue(a["lease_token"])
        self.assertTrue(b["duplicate"])
        self.assertEqual(len(self.store.query("SELECT * FROM doorbell_events WHERE action='free_activity'")),1)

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
        self.d=Doorbell(self.store,self.commands.append,clock=lambda:self.now,draw=lambda:199999)
    def tearDown(self): self.tmp.cleanup()
    def test_daily_floor_random_boundary_and_restart_dedupe(self):
        self.d.plan(); self.d.plan()
        self.assertEqual(len(self.store.query('SELECT * FROM peeper_free_draws')),1)
        self.assertEqual(len(self.store.query('SELECT * FROM doorbell_events')),2)
        self.d.draw=lambda:999999
        self.d.plan()
        self.assertEqual(self.store.query('SELECT roll FROM peeper_free_draws')[0]['roll'],199999)
        self.now+=3600;self.d.draw=lambda:200000;self.d.plan()
        self.assertEqual(len(self.store.query('SELECT * FROM doorbell_events')),2)
    def test_new_day_has_floor_without_phone_events(self):
        self.d.draw=lambda:999999;self.d.plan();self.now+=86400;self.d.plan()
        self.assertEqual(len(self.store.query('SELECT * FROM doorbell_events')),2)
    def test_concurrent_claim_and_send_once(self):
        self.d.draw=lambda:999999
        with ThreadPoolExecutor(2) as pool: runs=list(pool.map(lambda _:self.d.begin(),range(2)))
        self.assertEqual(sum(len(r['events']) for r in runs),1)
        r=next(r for r in runs if r['events']);e=r['events'][0]
        with ThreadPoolExecutor(2) as pool: sends=list(pool.map(lambda _:self.d.send(e['event_id'],r['lease_token'],'想起你了，留句话。'),range(2)))
        self.assertEqual(len(self.commands),1)
        self.assertEqual(sum(x['notification_queued'] for x in sends),1)
        self.d.phone_report(self.commands[0]['id'],True,'notification posted')
        self.assertEqual(self.store.query('SELECT status FROM peeper_chat_messages')[0]['status'],'delivered')
    def test_free_cannot_be_silenced_and_wrong_lease_cannot_send(self):
        r=self.d.begin();e=r['events'][0]
        self.assertFalse(self.d.silent(e['event_id'],r['lease_token'],'not necessary')['ok'])
        self.assertFalse(self.d.send(e['event_id'],'wrong','hello')['ok'])
        self.assertEqual(self.commands,[])
    def test_expired_and_test_rows_cannot_send(self):
        r=self.d.begin();e=r['events'][0]
        self.store.query('UPDATE doorbell_events SET is_test=1 WHERE event_id=?',(e['event_id'],))
        self.assertFalse(self.d.send(e['event_id'],r['lease_token'],'no')['ok'])
        self.assertTrue(self.d.silent(e['event_id'],r['lease_token'],'test')['ok'])
        self.assertEqual(self.commands,[])
    def test_lease_recovery(self):
        self.d.draw=lambda:999999;r=self.d.begin();self.now+=601;r2=self.d.begin()
        self.assertEqual(len(r2['events']),1)
        self.assertFalse(self.d.send(r['events'][0]['event_id'],r['lease_token'],'old lease')['ok'])
    def test_expired_lease_cannot_send_before_reclaim(self):
        self.d.draw=lambda:999999;r=self.d.begin();self.now+=600
        self.assertFalse(self.d.send(r['events'][0]['event_id'],r['lease_token'],'expired lease')['ok'])
        self.assertEqual(self.commands,[])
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

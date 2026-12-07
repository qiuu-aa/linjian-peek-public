import http.server
import json
import os
import tempfile
import threading
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path
from unittest.mock import patch
from urllib.request import Request, urlopen

from server.chat_doorbell import Doorbell, TZ
from server.mcp_events import Store


class ChatRoundTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.store=Store(str(Path(self.tmp.name)/'queue.sqlite'));self.store.migrate()
        self.now=datetime(2026,12,8,1,47,tzinfo=TZ).timestamp()
        self.commands=[]
        self.d=Doorbell(self.store,self.commands.append,clock=lambda:self.now,draw=lambda:999999)
        # Prior queued daily floor, so each test can focus on real-time decisions.
        self.store.query("INSERT INTO peeper_chat_messages(event_id,command_id,message,reason,created_at,status) VALUES('prior','prior','fixture','daily_minimum',?,'queued')",(int(self.now)-60,))

    def tearDown(self):self.tmp.cleanup()

    def phone(self,stage=2,expiry=900):
        event=str(uuid.uuid4())
        self.store.query("""INSERT INTO doorbell_events(channel_id,message_ts,slack_event_id,event_id,event_type,action,
          late_night_stage,occurred_at,expires_at,source_transport,device_id,payload_json)
          VALUES('mcp:android-phone',?,?,?,'late_night_active_candidate','late_night_followup',?,?,?,'mcp','android-phone','{}')""",
          (event,event,event,str(stage),datetime.fromtimestamp(self.now,TZ).isoformat(),int(self.now)+expiry))
        return event

    def complete(self,r):return self.d.rpc('chat_doorbell_complete',{'lease_token':r['lease_token']})

    def test_sent_and_silent_are_both_valid_no_quiet_hours_or_free_chat_cooldown_gate(self):
        second=self.phone(2);third=self.phone(3);r=self.d.begin()
        self.assertEqual(len(r['events']),2)
        self.assertTrue(self.d.send(second,r['lease_token'],'isolated stage two decision')['notification_queued'])
        self.assertTrue(self.d.silent(third,r['lease_token'],'model independently chose silence')['ok'])
        result=self.complete(r)
        self.assertTrue(result['business_success']);self.assertEqual(result['settled_events'],2)
        self.assertEqual(len(self.commands),1)

    def test_unhandled_claims_fail_completion_keep_faults_and_diagnose_no_call(self):
        self.d.fault();event=self.phone();r=self.d.begin()
        first=self.complete(r);second=self.complete(r)
        self.assertFalse(first['ok']);self.assertFalse(first['faults_reset'])
        self.assertEqual(first['consecutive_failures'],2);self.assertEqual(second['consecutive_failures'],2)
        self.assertEqual(first['unsettled_events'][0]['event_id'],event)
        self.assertEqual(first['unsettled_events'][0]['diagnosis'],'no_decision_recorded')
        self.assertEqual(first['unsettled_events'][0]['decision_attempts'],0)
        self.assertEqual(self.d.fault(r['lease_token'])['consecutive_failures'],2)
        self.assertTrue(self.d.silent(event,r['lease_token'],'recovered actual decision')['ok'])
        self.assertTrue(self.complete(r)['faults_reset'])

    def test_backend_rejection_is_distinct_from_model_not_calling_and_silent_retry_is_idempotent(self):
        event=self.phone();r=self.d.begin()
        rejected=self.d.silent(event,'wrong-lease','invalid')
        self.assertEqual(rejected['error_code'],'lease_mismatch')
        result=self.complete(r);detail=result['unsettled_events'][0]
        self.assertEqual(detail['diagnosis'],'decision_rejected_or_failed');self.assertEqual(detail['last_result'],'lease_mismatch')
        self.assertTrue(self.d.silent(event,r['lease_token'],'actual silence')['ok'])
        self.assertTrue(self.d.silent(event,r['lease_token'],'retry')['duplicate'])
        self.assertTrue(self.complete(r)['ok']);self.assertEqual(self.commands,[])

    def test_lease_expiry_reclaim_and_old_completion_cannot_hide_an_unprocessed_claim(self):
        event=self.phone();old=self.d.begin();self.now+=601
        self.assertEqual(self.d.send(event,old['lease_token'],'expired')['error_code'],'lease_expired')
        self.assertEqual(self.d.silent(event,old['lease_token'],'expired')['error_code'],'lease_expired')
        current=self.d.begin();self.assertEqual(current['events'][0]['event_id'],event)
        self.assertTrue(self.d.silent(event,current['lease_token'],'new valid owner')['ok'])
        self.assertFalse(self.complete(old)['ok']);self.assertTrue(self.complete(current)['ok'])
        self.assertEqual(self.commands,[])

    def test_expired_event_is_not_resent_or_mislabeled_silent_or_success(self):
        event=self.phone(expiry=30);r=self.d.begin();self.now+=31
        self.assertEqual(self.d.send(event,r['lease_token'],'expired')['error_code'],'event_expired')
        self.assertEqual(self.d.silent(event,r['lease_token'],'expired')['error_code'],'event_expired')
        self.d.begin() # existing expiry cleanup remains in effect
        self.assertFalse(self.complete(r)['ok']);self.assertEqual(self.commands,[])
        self.assertEqual(self.store.query('SELECT status,outcome FROM doorbell_events WHERE event_id=?',(event,))[0],{'status':'expired','outcome':'stale'})

    def test_queue_interface_failure_is_uncertain_never_successful_or_resent(self):
        event=self.phone();r=self.d.begin()
        def uncertain(command):self.commands.append(command);raise OSError('queue acknowledgement lost')
        self.d.queue_command=uncertain
        with self.assertRaises(OSError):self.d.send(event,r['lease_token'],'one attempt only')
        self.assertEqual(self.d.send(event,r['lease_token'],'retry')['error_code'],'notification_queue_uncertain')
        result=self.complete(r);self.assertFalse(result['ok'])
        self.assertEqual(result['unsettled_events'][0]['last_result'],'notification_queue_uncertain')
        self.assertEqual(len(self.commands),1)

    def test_lost_settlement_write_can_recover_from_actual_queue_record_without_resending(self):
        event=self.phone();r=self.d.begin();real=self.store.batch;injected=[False]
        def fail_after_queue(statements):
            if not injected[0] and any("SET status='queued'" in sql for sql,_ in statements):
                injected[0]=True;raise OSError('storage failed after actual enqueue')
            return real(statements)
        with patch.object(self.store,'batch',fail_after_queue):
            with self.assertRaises(OSError):self.d.send(event,r['lease_token'],'one queue only')
        self.assertFalse(self.complete(r)['ok'])
        self.assertFalse(self.d.send(event,r['lease_token'],'retry')['ok']);self.assertEqual(len(self.commands),1)

    def test_concurrent_send_and_completion_retries_never_duplicate_notifications_or_reset_new_faults(self):
        event=self.phone();r=self.d.begin()
        with ThreadPoolExecutor(4) as pool:sends=list(pool.map(lambda _:self.d.send(event,r['lease_token'],'once'),range(4)))
        self.assertEqual(sum(s['notification_queued'] for s in sends),1);self.assertEqual(len(self.commands),1)
        with ThreadPoolExecutor(4) as pool:done=list(pool.map(lambda _:self.complete(r),range(4)))
        self.assertTrue(all(d['ok'] for d in done));self.assertEqual(sum(not d['duplicate'] for d in done),1)
        self.d.fault();self.assertTrue(self.complete(r)['duplicate'])
        self.assertEqual(self.store.query("SELECT count FROM peeper_chat_faults WHERE key='execution'")[0]['count'],1)

    def test_round_receipts_survive_restart_and_legacy_complete_is_only_unambiguous(self):
        event=self.phone();r=self.d.begin()
        restarted=Doorbell(Store(self.store.path),self.commands.append,clock=lambda:self.now,draw=lambda:999999)
        self.assertFalse(restarted.rpc('chat_doorbell_complete',{})['ok'])
        self.assertTrue(restarted.silent(event,r['lease_token'],'restart decision')['ok'])
        self.assertTrue(restarted.rpc('chat_doorbell_complete',{})['ok'])
        a=restarted.begin();b=restarted.begin()
        self.assertEqual(restarted.rpc('chat_doorbell_complete',{})['error_code'],'round_lease_required')
        self.assertTrue(restarted.complete(a['lease_token'])['ok']);self.assertTrue(restarted.complete(b['lease_token'])['ok'])

    def test_completion_rechecks_lost_lease_atomically_before_resetting_faults(self):
        event=self.phone();r=self.d.begin();self.d.fault(r['lease_token'])
        self.assertTrue(self.d.silent(event,r['lease_token'],'valid before race')['ok'])
        real=self.store.batch;injected=[False]
        def lose_lease_before_commit(statements):
            if not injected[0] and any("SET status='completed',completed_at" in sql for sql,_ in statements):
                injected[0]=True
                real([('UPDATE doorbell_events SET lease_token=NULL WHERE event_id=?',(event,))])
            return real(statements)
        with patch.object(self.store,'batch',lose_lease_before_commit):
            result=self.complete(r)
        self.assertFalse(result['ok']);self.assertTrue(result['unsettled_events'][0]['lease_lost'])
        self.assertEqual(self.store.query("SELECT count FROM peeper_chat_faults WHERE key='execution'")[0]['count'],1)


class HTTPCompletionTests(unittest.TestCase):
    def test_business_failure_and_duplicate_success_never_reset_process_storage_faults(self):
        from server import linjian_server
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ,{'LINJIAN_DATA_DIR':directory,'LINJIAN_TOKEN':'isolated-round-token','MCP_EVENTS_ENABLED':'false'}):
            state=linjian_server.State();store=Store(str(Path(directory)/'queue.sqlite'));store.migrate()
            state.chat_doorbell=Doorbell(store,state.queue_chat_notification,draw=lambda:999999)
            state.chat_doorbell_storage_failures=2
            handler=type('RoundHandler',(linjian_server.Handler,),{'state':state,'log_message':lambda *_:None})
            server=http.server.ThreadingHTTPServer(('127.0.0.1',0),handler);thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
            def rpc(action,args={}):
                req=Request(f'http://127.0.0.1:{server.server_port}/api/command',data=json.dumps({'action':action,'text':json.dumps(args)}).encode(),headers={'X-Auth-Token':state.token,'Content-Type':'application/json'})
                with urlopen(req) as response:return json.load(response)
            try:
                r=rpc('chat_doorbell_begin');self.assertFalse(rpc('chat_doorbell_complete',{'lease_token':r['lease_token']})['ok']);self.assertEqual(state.chat_doorbell_storage_failures,2)
                for e in r['events']:self.assertTrue(rpc('chat_doorbell_send',{'event_id':e['event_id'],'lease_token':r['lease_token'],'message':'isolated queue fixture'})['ok'])
                self.assertTrue(rpc('chat_doorbell_complete',{'lease_token':r['lease_token']})['ok']);self.assertEqual(state.chat_doorbell_storage_failures,0)
                state.chat_doorbell_storage_failures=2
                self.assertTrue(rpc('chat_doorbell_complete',{'lease_token':r['lease_token']})['duplicate']);self.assertEqual(state.chat_doorbell_storage_failures,2)
                with patch.object(state.chat_doorbell,'rpc',side_effect=OSError('storage offline')):
                    error=rpc('chat_doorbell_complete',{'lease_token':r['lease_token']})
                self.assertFalse(error['ok']);self.assertTrue(error['request_received']);self.assertTrue(error['alert_user']);self.assertEqual(error['operation'],'chat_doorbell_complete')
            finally:server.shutdown();server.server_close();thread.join()

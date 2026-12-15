import time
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
        event=self.phone();old=self.d.begin();self.now+=600
        self.assertEqual(self.d.send(event,old['lease_token'],'expired')['error_code'],'lease_expired')
        self.assertEqual(self.d.silent(event,old['lease_token'],'expired')['error_code'],'lease_expired')
        current=self.d.begin();self.assertEqual(current['events'][0]['event_id'],event)
        self.assertTrue(self.d.silent(event,current['lease_token'],'new valid owner')['ok'])
        self.assertFalse(self.complete(old)['ok']);self.assertTrue(self.complete(current)['ok'])
        self.assertEqual(self.commands,[])

    def test_near_expiry_phone_event_is_not_crowded_out_by_ordinary_draws(self):
        now=int(self.now)
        for i in range(6):
            self.d.free(f'extra:{i}','hourly_random',now,now+3600)
        phone=self.phone(expiry=90)
        r=self.d.begin()
        self.assertEqual(len(r['events']),5)
        self.assertIn(phone,{e['event_id'] for e in r['events']})

    def test_expired_share_lease_does_not_turn_into_an_ordinary_knock(self):
        share=self.d.rpc('chat_doorbell_activity',{'run_id':'synthetic-formal-run'})
        self.now+=600
        ordinary=self.d.begin()
        self.assertNotIn(share['event_id'],{e['event_id'] for e in ordinary['events']})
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
        command_id=self.commands[0]['id']
        self.d.phone_report(command_id,True,'synthetic device acknowledgement')
        self.d.phone_report(command_id,False,'stale duplicate failure')
        result=self.d.send(event,r['lease_token'],'do not enqueue again')
        self.assertTrue(result['queue_confirmed'])
        self.assertFalse(result['notification_queued'])
        self.assertEqual(result['command_id'],command_id)
        self.assertFalse(result['contact_recorded'])
        self.assertTrue(self.d.rpc('chat_doorbell_recorded',{'event_id':event})['ok'])
        self.assertTrue(self.d.send(event,r['lease_token'],'still do not resend')['contact_recorded'])
        self.assertTrue(self.complete(r)['business_success'])
        row=self.d.receipt(r['lease_token'])['rounds'][0]
        self.assertEqual(row['sent'],1)
        self.assertGreater(row['decision_attempts'],0)
        self.assertEqual(len(self.commands),1)

    def test_late_phone_ack_does_not_reopen_failed_round_or_reclaim_sent_event(self):
        event=self.phone(expiry=3600)
        old=self.d.begin()
        def uncertain(command):
            self.commands.append(command)
            raise OSError('acknowledgement lost')
        self.d.queue_command=uncertain
        with self.assertRaises(OSError):
            self.d.send(event,old['lease_token'],'exactly one attempt')
        self.now+=601
        self.assertEqual(self.d.begin()['events'],[])
        self.d.phone_report(self.commands[0]['id'],True,'device confirmed')
        row=self.d.receipt(old['lease_token'])['rounds'][0]
        self.assertFalse(row['business_success'])
        self.assertEqual(row['error_code'],'lease_expired')
        self.assertEqual(row['sent'],1)
        self.assertEqual(self.d.begin()['events'],[])
        self.assertEqual(len(self.commands),1)

    def test_concurrent_send_and_completion_retries_never_duplicate_notifications_or_reset_new_faults(self):
        event=self.phone();r=self.d.begin()
        with ThreadPoolExecutor(4) as pool:sends=list(pool.map(lambda _:self.d.send(event,r['lease_token'],'once'),range(4)))
        self.assertEqual(sum(s['notification_queued'] for s in sends),1);self.assertEqual(len(self.commands),1)
        with ThreadPoolExecutor(4) as pool:done=list(pool.map(lambda _:self.complete(r),range(4)))
        self.assertTrue(all(d['ok'] for d in done));self.assertEqual(sum(not d['duplicate'] for d in done),1)
        self.d.fault();self.assertTrue(self.complete(r)['duplicate'])
        self.assertEqual(self.store.query("SELECT count FROM peeper_chat_faults WHERE key='execution'")[0]['count'],1)

    def test_empty_begin_is_final_and_old_completion_is_idempotent(self):
        self.d.fault()
        result=self.d.begin()
        self.assertTrue(result['round_completed'] and result['business_success'] and result['faults_reset'])
        self.assertFalse(result['completion_requires_settlement'])
        lease=result['lease_token']
        receipt=self.d.receipt(lease)
        row=receipt['rounds'][0]
        self.assertTrue(row['business_success'])
        self.assertEqual(row['completed_at'],row['started_at'])
        self.assertEqual(row['completion_attempts'],0)
        self.assertNotIn(lease,json.dumps(receipt))
        self.now+=601
        self.assertTrue(self.d.complete(lease)['duplicate'])
        self.assertEqual(receipt,self.d.receipt(lease))
        self.assertFalse(self.commands)

    def test_concurrent_empty_begin_does_not_settle_a_claim_or_clear_its_fault(self):
        event=self.phone()
        r=self.d.begin();lease=r['lease_token']
        self.assertFalse(r['round_completed'])
        self.d.fault(lease)
        empty=self.d.begin()
        self.assertTrue(empty['round_completed'])
        self.assertFalse(empty['faults_reset'])
        self.assertEqual(self.store.query("SELECT count FROM peeper_chat_faults WHERE key='execution'")[0]['count'],1)
        self.assertFalse(self.d.receipt(lease)['rounds'][0]['business_success'])
        self.assertEqual(self.d.receipt(uuid.uuid4().hex)['rounds'],[])
        self.assertEqual(Doorbell(self.store,self.commands.append,device='other').receipt(lease)['rounds'],[])
        self.d.silent(event,lease,'private reason')
        self.assertTrue(self.d.complete(lease)['business_success'])
        receipt=self.d.rpc('chat_doorbell_receipt',{})
        self.assertNotIn('private reason',json.dumps(receipt))
        self.assertNotIn(event,json.dumps(receipt))
        self.assertEqual(self.d.receipt(lease)['rounds'][0]['silent'],1)

    def test_round_receipts_survive_restart_and_legacy_complete_is_only_unambiguous(self):
        event=self.phone();r=self.d.begin()
        restarted=Doorbell(Store(self.store.path),self.commands.append,clock=lambda:self.now,draw=lambda:999999)
        self.assertFalse(restarted.rpc('chat_doorbell_complete',{})['ok'])
        self.assertTrue(restarted.silent(event,r['lease_token'],'restart decision')['ok'])
        self.assertTrue(restarted.rpc('chat_doorbell_complete',{})['ok'])
        first=self.phone();a=restarted.begin()
        second=self.phone();b=restarted.begin()
        self.assertEqual(restarted.rpc('chat_doorbell_complete',{})['error_code'],'round_lease_required')
        restarted.silent(first,a['lease_token'],'first')
        restarted.silent(second,b['lease_token'],'second')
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


    def test_cross_source_reservation_and_exceptions(self):
        def candidate(kind):
            event=self.phone(expiry=20000)
            self.store.query("UPDATE doorbell_events SET event_type=? WHERE event_id=?",(kind,event))
            return event
        hour=self.d.free('hour:sample','hourly_random',int(self.now),int(self.now)+3600)
        casual=candidate('casual_random_candidate')
        r=self.d.begin()
        lease=r['lease_token']
        other=Doorbell(Store(self.store.path), self.commands.append, clock=lambda:self.now)
        with ThreadPoolExecutor(2) as pool:
            results=list(pool.map(lambda x:x[0].send(x[1],lease,'fixture','morning'),[(self.d,hour),(other,casual)]))
        self.assertEqual(sum(x['notification_queued'] for x in results),1)
        self.assertEqual(len(self.commands),1)
        blocked=casual if results[0]['notification_queued'] else hour
        retry=self.d.send(blocked,lease,'retry')
        self.assertTrue(retry['duplicate'])
        self.assertEqual(retry['reason'],'free_chat_cooldown')
        self.assertTrue(self.complete(r)['business_success'])
        for kind,reason in [('morning_return_candidate','morning'),('late_night_active_candidate','other'),('meal_window_candidate','timely')]:
            e=candidate(kind)
            r=self.d.begin()
            self.assertTrue(self.d.send(e,r['lease_token'],'fixture',reason)['notification_queued'])
            self.assertTrue(self.complete(r)['business_success'])

    def test_midnight_and_activity_share_boundary(self):
        self.now=datetime(2026,12,8,23,55,tzinfo=TZ).timestamp()
        def share(key):
            a=self.d.rpc('chat_doorbell_activity',{'run_id':key})
            return self.d.send(a['event_id'],a['lease_token'],'fixture')
        self.assertTrue(share('first')['notification_queued'])
        self.now+=8999
        self.assertEqual(share('second')['reason'],'free_chat_cooldown')
        self.now+=1
        self.assertTrue(share('third')['notification_queued'])
        self.assertEqual(len(self.commands),2)

    def test_legacy_chat_and_unknown_queue_result_prevent_another_attempt(self):
        self.store.query("INSERT INTO peeper_chat_messages(event_id,command_id,message,reason,created_at,status) VALUES('prior','prior','fixture','hourly_random',?,'queued')",(int(self.now)-60,))
        def attempt(key):
            a=self.d.rpc('chat_doorbell_activity',{'run_id':key})
            return self.d.send(a['event_id'],a['lease_token'],'fixture')
        self.assertEqual(attempt('blocked')['reason'],'free_chat_cooldown')
        self.d.phone_report('prior',False,'failed')
        with patch.object(self.d,'queue_command',side_effect=OSError('lost response')):
            with self.assertRaises(OSError):
                attempt('unknown')
        self.assertEqual(attempt('blocked-again')['reason'],'free_chat_cooldown')
        self.assertFalse(self.commands)

    def test_pending_old_floor_settles_without_contact(self):
        e=self.d.free('daily:old','daily_minimum',int(self.now),int(self.now)+900)
        r=self.d.begin()
        self.assertEqual(self.d.send(e,r['lease_token'],'fixture')['reason'],'daily_disabled')
        self.assertTrue(self.complete(r)['business_success'])
        self.assertFalse(self.commands)

class HTTPCompletionTests(unittest.TestCase):
    def test_business_failure_and_duplicate_success_never_reset_process_storage_faults(self):
        from server import linjian_server
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ,{'LINJIAN_DATA_DIR':directory,'LINJIAN_TOKEN':'isolated-round-token','MCP_EVENTS_ENABLED':'false'}):
            state=linjian_server.State();store=Store(str(Path(directory)/'queue.sqlite'));store.migrate()
            state.chat_doorbell=Doorbell(store,state.queue_chat_notification,draw=lambda:999999)
            state.chat_doorbell.free("hour:fixture","hourly_random",int(time.time()),int(time.time())+900)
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

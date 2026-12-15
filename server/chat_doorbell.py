"""Deterministic free-message planning and the existing Chat doorbell queue API."""
import json
import secrets
import threading
import time
import uuid
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

if __package__:
    from .event_policy import IMPORTANT_PHONE_TYPES
else:
    from event_policy import IMPORTANT_PHONE_TYPES

CHAT_INTERVAL = 150 * 60
TIMELY_CANDIDATES = {'meal_window_candidate', 'long_app_session_candidate',
                     'shopping_or_takeout_candidate', 'travel_candidate', 'metric_threshold_candidate'}

TZ = ZoneInfo('Asia/Shanghai')
SCHEMA = [
    "CREATE TABLE IF NOT EXISTS peeper_free_draws (slot TEXT PRIMARY KEY,day TEXT NOT NULL,roll INTEGER NOT NULL,selected INTEGER NOT NULL)",
    "CREATE TABLE IF NOT EXISTS peeper_chat_messages (event_id TEXT PRIMARY KEY,command_id TEXT NOT NULL UNIQUE,message TEXT NOT NULL,reason TEXT NOT NULL,created_at INTEGER NOT NULL,status TEXT NOT NULL,phone_result TEXT,contact_recorded INTEGER NOT NULL DEFAULT 0)",
    "CREATE TABLE IF NOT EXISTS peeper_chat_faults (key TEXT PRIMARY KEY,count INTEGER NOT NULL DEFAULT 0,alerted INTEGER NOT NULL DEFAULT 0,last_at INTEGER NOT NULL)",
]

class Doorbell:
    def __init__(self, store, queue_command, device='android-phone', clock=time.time, draw=None):
        self.store, self.queue_command, self.device = store, queue_command, device
        self.clock, self.draw = clock, draw or (lambda: secrets.randbelow(1000000))
        self.stop = threading.Event()
        self.store.batch([(sql, ()) for sql in SCHEMA])

    def free(self, key, reason, now, expiry):
        event_id = 'free:' + key
        payload = json.dumps({'id': event_id, 'device_id': self.device, 'source': 'free_message',
                              'type': 'free_message', 'action': reason, 'required': False}, ensure_ascii=False)
        self.store.query("""INSERT INTO doorbell_events
          (channel_id,message_ts,slack_event_id,event_id,event_type,action,occurred_at,expires_at,is_test,source_transport,device_id,payload_json)
          VALUES(?,?,?,?,?,?,?,?,0,'free',?,?) ON CONFLICT DO NOTHING""",
          ('free:'+self.device,event_id,event_id,event_id,'free_message',reason,datetime.fromtimestamp(now,TZ).isoformat(),expiry,self.device,payload))
        return event_id

    def plan(self):
        now = int(self.clock())
        local = datetime.fromtimestamp(now,TZ)
        # Match the existing hourly fallback's minute, including a delayed run.
        slot_time = local.replace(minute=41,second=0,microsecond=0)
        if local < slot_time: slot_time -= timedelta(hours=1)
        day = local.date().isoformat()
        end = int((local.replace(hour=0,minute=0,second=0,microsecond=0)+timedelta(days=1)).timestamp())
        if slot_time.date() != local.date(): return
        slot = slot_time.strftime('%Y-%m-%dT%H')
        selected = self.store.query('SELECT selected FROM peeper_free_draws WHERE slot=?', (slot,))
        if not selected:
            roll = self.draw()
            selected = self.store.query(
                "INSERT INTO peeper_free_draws(slot,day,roll,selected) VALUES(?,?,?,?) ON CONFLICT DO NOTHING RETURNING slot,roll,selected",
                (slot, day, roll, int(roll < 200000)),
            )
            if not selected:  # Another planner committed this hour's draw.
                selected = self.store.query('SELECT selected FROM peeper_free_draws WHERE slot=?', (slot,))
        if selected and selected[0]['selected']:
            self.free('hour:'+slot,'hourly_random',now,end)

    def run(self):
        while not self.stop.is_set():
            try:
                self.plan()
                local=datetime.fromtimestamp(self.clock(),TZ)
                deadline=local.replace(minute=41,second=0,microsecond=0)
                if deadline<=local: deadline+=timedelta(hours=1)
                delay=max(1,deadline.timestamp()-self.clock())
            except Exception: delay=60
            self.stop.wait(delay)

    def reset_if_completed(self,lease,completion_key,now):
        return ("""INSERT INTO peeper_chat_faults(key,count,alerted,last_at) SELECT 'execution',0,0,? WHERE EXISTS
            (SELECT 1 FROM peeper_chat_rounds WHERE lease_token=? AND status='completed' AND completion_key=?)
            AND NOT EXISTS(SELECT 1 FROM peeper_chat_rounds WHERE device_id=? AND status='open' AND lease_token<>?)
            ON CONFLICT(key) DO UPDATE SET count=0,alerted=0 RETURNING key""",(now,lease,completion_key,self.device,lease))

    def begin(self):
        self.plan()
        now=int(self.clock()); lease=uuid.uuid4().hex
        completion_key=uuid.uuid4().hex
        result=self.store.batch([
          ("UPDATE doorbell_events SET status='expired',completed_at=?,outcome='stale' WHERE status IN ('pending','processing') AND expires_at<=? AND notification_attempted_at IS NULL",(now,now)),
          ("UPDATE peeper_chat_rounds SET status='failed',completed_at=?,error_code='lease_expired' WHERE device_id=? AND status='open' AND lease_until<=?",(now,self.device,now)),
          ("INSERT INTO peeper_chat_rounds(lease_token,device_id,started_at,lease_until) VALUES(?,?,?,?)",(lease,self.device,now,now+600)),
          ("""UPDATE doorbell_events SET status='processing',lease_token=?,lease_until=?
            WHERE (channel_id,message_ts) IN (SELECT channel_id,message_ts FROM doorbell_events
            WHERE COALESCE(source_transport,'')!='autonomy' AND COALESCE(action,'')!='free_activity'
            AND expires_at>? AND notification_attempted_at IS NULL AND (status='pending' OR (status='processing' AND lease_until<=?))
            ORDER BY CASE WHEN source_transport='free' OR event_type='casual_random_candidate' THEN 1 ELSE 0 END,
              expires_at,created_at LIMIT 5)
            AND notification_attempted_at IS NULL AND (status='pending' OR (status='processing' AND lease_until<=?)) RETURNING *""",(lease,now+600,now,now,now)),
          ("""INSERT INTO peeper_chat_claims(lease_token,event_id,claimed_at,event_expires_at)
            SELECT ?,event_id,?,expires_at FROM doorbell_events WHERE lease_token=? AND status='processing'""",(lease,now,lease)),
          # Claim and close atomically. No explicit complete call is counted here.
          ("""UPDATE peeper_chat_rounds SET status='completed',completed_at=?,completion_key=?
            WHERE lease_token=? AND status='open' AND NOT EXISTS
            (SELECT 1 FROM peeper_chat_claims WHERE lease_token=?) RETURNING lease_token""",(now,completion_key,lease,lease)),
          self.reset_if_completed(lease,completion_key,now),
          ("SELECT event_id,payload_json,occurred_at,expires_at FROM doorbell_events WHERE source_transport='autonomy' AND status='pending' AND expires_at>? ORDER BY occurred_at LIMIT 10", (now,)),
        ])
        closed=bool(result[5])
        return {'ok':True,'lease_token':lease,'lease_until':now+600,'events':result[3], 'quiet_supported':False,
                'completion_requires_settlement':not closed,'complete_args':{'lease_token':lease},
                'round_completed':closed,'faults_reset':bool(result[6]),'activity_opportunities':result[7],
                **({'business_success':True} if closed else {})}

    def receipt(self,lease=None):
        # Only public settlement facts. Never return leases, notification content or event payloads.
        rows=self.store.query("""SELECT r.started_at,r.lease_until,r.status,r.completed_at,r.error_code,
          r.completion_attempts,COUNT(c.event_id) AS claimed,
          COALESCE(SUM(c.decision_attempts),0) AS decision_attempts,
          COUNT(CASE WHEN c.settled_status='silent' THEN 1 END) AS silent,
          COUNT(CASE WHEN c.settled_status='sent' THEN 1 END) AS sent
          FROM peeper_chat_rounds r LEFT JOIN peeper_chat_claims c ON c.lease_token=r.lease_token
          WHERE r.device_id=? AND (? IS NULL OR r.lease_token=?)
          GROUP BY r.lease_token ORDER BY r.started_at DESC,r.rowid DESC LIMIT 10""",(self.device,lease,lease))
        for row in rows:
            row['business_success']=row['status']=='completed'
            row['lease_expired']=row['status']=='open' and row['lease_until']<=int(self.clock())
        return {'ok':True,'rounds':rows}

    def contact_kind(self, event, requested, now):
        # Never grant a reminder exception solely on a caller-supplied label.
        kind = event['event_type']
        if event['source_transport'] == 'free' or kind == 'casual_random_candidate':
            return 'free_chat'
        if kind == 'late_night_active_candidate' or kind in IMPORTANT_PHONE_TYPES:
            return 'other' if requested != 'free_chat' else 'free_chat'
        if kind == 'morning_return_candidate' and requested != 'free_chat':
            return 'morning'
        if kind == 'app_open' and requested == 'morning' and 6 <= datetime.fromtimestamp(now,TZ).hour < 12:
            return 'morning'
        if kind in TIMELY_CANDIDATES and requested == 'timely':
            return 'other'
        return 'free_chat'

    def send(self, event_id, lease, message, reason_type=None):
        if not isinstance(message,str) or not message.strip() or len(message)>4000: raise ValueError('Message required, maximum 4000 characters')
        now=int(self.clock()); command_id=str(uuid.uuid4())
        self.decision(event_id,lease,'send','received',now,is_call=True)
        events = self.store.query('SELECT * FROM doorbell_events WHERE event_id=?',(event_id,))
        kind = self.contact_kind(events[0],reason_type,now) if events else 'free_chat'
        # D1 batch is transactional. Reserve before the external queue call so two
        # different leases cannot both observe an empty interval.
        blocked, _, inserted = self.store.batch([
          ("""UPDATE doorbell_events SET status='silent',completed_at=?,
            outcome=CASE WHEN action='daily_minimum' THEN 'daily_disabled' ELSE 'free_chat_cooldown' END
            WHERE event_id=? AND lease_token=? AND lease_until>? AND expires_at>? AND status='processing'
              AND notification_attempted_at IS NULL AND is_test=0 AND COALESCE(source_transport,'')!='autonomy'
              AND (action='daily_minimum' OR (?='free_chat' AND EXISTS (
                SELECT 1 FROM peeper_chat_messages WHERE created_at>?
                  AND reason IN ('free_chat','hourly_random','daily_minimum','free_activity')
                  AND status IN ('sending','queued','delivered','uncertain'))))
            RETURNING outcome""",(now,event_id,lease,now,now,kind,now-CHAT_INTERVAL)),
          ("""UPDATE doorbell_events SET status='sending',notification_attempted_at=? WHERE event_id=? AND lease_token=? AND lease_until>? AND status='processing' AND is_test=0 AND COALESCE(source_transport,'')!='autonomy' AND expires_at>? AND notification_attempted_at IS NULL RETURNING event_id""",(now,event_id,lease,now,now)),
          ("""INSERT INTO peeper_chat_messages(event_id,command_id,message,reason,created_at,status)
            SELECT event_id,?,?,?,?,'sending' FROM doorbell_events
            WHERE event_id=? AND lease_token=? AND status='sending' AND COALESCE(source_transport,'')!='autonomy' ON CONFLICT DO NOTHING RETURNING *""",(command_id,message,kind,now,event_id,lease)),
        ])
        if blocked:
            reason = blocked[0]['outcome']
            self.decision(event_id,lease,'send',reason,now,'silent')
            return {'ok':True,'settled':True,'notification_queued':False,'reason':reason}
        if not inserted:
            existing=self.store.query('SELECT * FROM peeper_chat_messages WHERE event_id=?',(event_id,))
            event=self.store.query('SELECT * FROM doorbell_events WHERE event_id=?',(event_id,))
            if (event and event[0]['lease_token']==lease and event[0]['status']=='silent'
                    and event[0]['outcome'] in ('daily_disabled','free_chat_cooldown')):
                return {'ok':True,'settled':True,'duplicate':True,'notification_queued':False,'reason':event[0]['outcome']}
            if existing and event and event[0]['lease_token']==lease and existing[0]['status'] in ('queued','delivered'):
                self.decision(event_id,lease,'send','already_queued',now,'sent')
                return {'ok':True,'duplicate':True,'message':existing[0]['message'],'notification_queued':False,
                        'queue_confirmed':True,'command_id':existing[0]['command_id'],
                        'contact_key':'peeper-doorbell:'+event_id,'contact_recorded':bool(existing[0]['contact_recorded'])}
            code=self.rejection(event_id,lease,now)
            if existing and event and event[0]['lease_token']==lease:
                code='notification_queue_uncertain' if existing[0]['status']=='uncertain' else 'send_in_progress_or_failed'
            self.decision(event_id,lease,'send',code,now)
            return {'ok':False,'business_success':False,'duplicate':bool(existing),'notification_queued':False,'error_code':code,'request_received':True}
        cmd={'id':command_id,'device_id':self.device,'action':'send_notification','app':'','package':'',
             'payload':{'title':'先生','message':message},'status':'pending','created_at':datetime.fromtimestamp(now,TZ).isoformat()}
        cmd.update(cmd['payload'])
        try:
            self.queue_command(cmd)
        except Exception:
            self.store.batch([("UPDATE peeper_chat_messages SET status='uncertain' WHERE event_id=? AND status='sending'",(event_id,)),
              ("UPDATE doorbell_events SET status='uncertain',completed_at=?,outcome='notification_queue_uncertain' WHERE event_id=? AND status='sending'",(now,event_id))])
            self.decision(event_id,lease,'send','notification_queue_uncertain',now,'uncertain')
            raise
        self.store.batch([("UPDATE peeper_chat_messages SET status='queued' WHERE event_id=? AND status='sending'",(event_id,)),
          ("UPDATE doorbell_events SET status='sent',completed_at=?,outcome='notification_queued' WHERE event_id=? AND lease_token=? AND status='sending'",(now,event_id,lease))])
        self.decision(event_id,lease,'send','notification_queued',now,'sent')
        return {'ok':True,'notification_queued':True,'command_id':command_id,'message':message,'contact_key':'peeper-doorbell:'+event_id,'reason_type':kind,'quiet_supported':False}

    def silent(self, event_id, lease, reason):
        now=int(self.clock())
        self.decision(event_id,lease,'silent','received',now,is_call=True)
        rows=self.store.query("UPDATE doorbell_events SET status='silent',completed_at=?,outcome=? WHERE event_id=? AND lease_token=? AND lease_until>? AND expires_at>? AND status='processing' AND notification_attempted_at IS NULL AND COALESCE(source_transport,'')!='autonomy' RETURNING event_id",(now,str(reason)[:250],event_id,lease,now,now))
        if rows:
            self.decision(event_id,lease,'silent','silent',now,'silent')
            return {'ok':True,'settled':True,'duplicate':False}
        event=self.store.query('SELECT * FROM doorbell_events WHERE event_id=?',(event_id,))
        if event and event[0]['lease_token']==lease and event[0]['status']=='silent':
            self.decision(event_id,lease,'silent','already_silent',now,'silent')
            return {'ok':True,'settled':True,'duplicate':True}
        code=self.rejection(event_id,lease,now)
        self.decision(event_id,lease,'silent',code,now)
        return {'ok':False,'settled':False,'business_success':False,'error_code':code,'request_received':True}

    def rejection(self,event_id,lease,now):
        rows=self.store.query('SELECT * FROM doorbell_events WHERE event_id=?',(event_id,))
        if not rows:return 'event_not_found'
        event=rows[0]
        if event['source_transport']=='autonomy':return 'activity_has_no_notification_permission'
        if event['lease_token']!=lease:return 'lease_mismatch'
        if event['expires_at']<=now:return 'event_expired'
        if (event['lease_until'] or 0)<=now:return 'lease_expired'
        if event['is_test']:return 'test_event_cannot_send'
        return 'event_not_processing'

    def decision(self,event_id,lease,action,result,now,settled=None,is_call=False):
        # Diagnostic metadata only: no message, screen contents or model reasoning.
        # A wrong-token attempt is also visible on the current claimed event.
        self.store.query("""UPDATE peeper_chat_claims SET decision_attempts=decision_attempts+?,last_action=?,last_result=?,last_attempt_at=?,
          settled_status=COALESCE(?,settled_status) WHERE event_id=? AND (lease_token=? OR lease_token IN
          (SELECT lease_token FROM doorbell_events WHERE event_id=?))""",(int(is_call),action,result,now,settled,event_id,lease,event_id))

    def resolve_round(self,lease):
        if lease:
            rows=self.store.query('SELECT * FROM peeper_chat_rounds WHERE lease_token=? AND device_id=?',(lease,self.device))
            return rows[0] if rows else None
        # Compatibility for the existing complete {} prompt: infer only one
        # unambiguous open round. Never guess the latest among concurrent runs.
        rows=self.store.query("SELECT * FROM peeper_chat_rounds WHERE device_id=? AND status='open' ORDER BY started_at DESC LIMIT 2",(self.device,))
        return rows[0] if len(rows)==1 else None

    def complete(self,lease=None):
        round=self.resolve_round(lease)
        if not round:return {'ok':False,'business_success':False,'error_code':'round_lease_required','faults_reset':False,'request_received':True}
        lease=round['lease_token'];now=int(self.clock())
        if round['status']=='completed':return {'ok':True,'business_success':True,'duplicate':True,'faults_reset':False,'lease_token':lease}
        claims=self.store.query("""SELECT c.*,q.status AS event_status,q.lease_token AS current_lease,q.expires_at,q.notification_attempted_at,
          m.status AS message_status FROM peeper_chat_claims c LEFT JOIN doorbell_events q ON q.event_id=c.event_id
          LEFT JOIN peeper_chat_messages m ON m.event_id=c.event_id WHERE c.lease_token=? ORDER BY c.event_id""",(lease,))
        unresolved=[]
        for c in claims:
            settled=(c['current_lease']==lease and (
                c['event_status']=='silent' or (c['event_status']=='sent' and c['notification_attempted_at'] is not None and c['message_status'] in ('queued','delivered'))))
            if settled:continue
            diagnosis='no_decision_recorded' if not c['decision_attempts'] else 'decision_rejected_or_failed'
            unresolved.append({'event_id':c['event_id'],'status':c['event_status'],'diagnosis':diagnosis,
                               'decision_attempts':c['decision_attempts'],'last_action':c['last_action'],'last_result':c['last_result'],
                               'lease_lost':c['current_lease']!=lease,'event_expired':c['event_expires_at']<=now})
        if unresolved or round['status']!='open' or round['lease_until']<=now:
            code='unsettled_events' if unresolved else 'round_lease_expired'
            self.store.query("UPDATE peeper_chat_rounds SET error_code=?,completion_attempts=completion_attempts+1 WHERE lease_token=?",(code,lease))
            failure=self.fault(lease)
            return {**failure,'ok':False,'business_success':False,'error_code':code,'lease_token':lease,
                    'unsettled_events':unresolved,'faults_reset':False,'request_received':True,
                    'diagnostic_note':'No persisted call is not proof of no HTTP request during a storage outage; correlate request_received and MCP errors.'}
        # Recheck settlement in the same transaction as the successful CAS/reset;
        # a reclaimed/expired event can never be disguised as a silent decision.
        completion_key=uuid.uuid4().hex
        result=self.store.batch([
          ("""UPDATE peeper_chat_rounds SET status='completed',completed_at=?,completion_key=?,error_code=NULL,completion_attempts=completion_attempts+1
            WHERE lease_token=? AND status='open' AND lease_until>? AND NOT EXISTS
            (SELECT 1 FROM peeper_chat_claims c LEFT JOIN doorbell_events q ON q.event_id=c.event_id
             LEFT JOIN peeper_chat_messages m ON m.event_id=c.event_id WHERE c.lease_token=? AND
             (q.event_id IS NULL OR COALESCE(q.lease_token,'')<>? OR NOT(q.status='silent' OR (q.status='sent' AND q.notification_attempted_at IS NOT NULL AND COALESCE(m.status,'') IN ('queued','delivered'))))) RETURNING lease_token""",(now,completion_key,lease,now,lease,lease)),
          self.reset_if_completed(lease,completion_key,now),
        ])
        if not result[0]:return self.complete(lease)
        return {'ok':True,'business_success':True,'duplicate':False,'lease_token':lease,'settled_events':len(claims),'faults_reset':bool(result[1])}

    def phone_report(self, command_id, ok, result):
        # A positive phone receipt can confirm an already queued command even
        # if the original settlement write was lost. Never enqueue here.
        if not ok:
            self.store.query("UPDATE peeper_chat_messages SET status='failed',phone_result=? WHERE command_id=? AND status<>'delivered'",
                             (str(result)[:1000],command_id))
            return
        now=int(self.clock())
        self.store.batch([
          ("UPDATE peeper_chat_messages SET status='delivered',phone_result=? WHERE command_id=? AND status<>'delivered'",
           (str(result)[:1000],command_id)),
          ("""UPDATE doorbell_events SET status='sent',completed_at=?,outcome='notification_queued'
            WHERE status IN ('sending','uncertain') AND notification_attempted_at IS NOT NULL AND device_id=?
            AND event_id IN (SELECT event_id FROM peeper_chat_messages WHERE command_id=? AND status='delivered')""",
           (now,self.device,command_id)),
          ("""UPDATE peeper_chat_claims SET settled_status='sent'
            WHERE (event_id,lease_token) IN (
              SELECT e.event_id,e.lease_token FROM doorbell_events e
              JOIN peeper_chat_messages m ON m.event_id=e.event_id
              WHERE m.command_id=? AND m.status='delivered' AND e.status='sent' AND e.device_id=?)""",
           (command_id,self.device)),
        ])

    def fault(self,lease=None):
        round=self.resolve_round(lease)
        if lease and not round:return {'ok':False,'error_code':'round_not_found','faults_reset':False}
        if round and round['status']=='completed':
            counter=self.store.query("SELECT count,alerted FROM peeper_chat_faults WHERE key='execution'")
            return {'ok':True,'duplicate':True,'alert_user':False,'consecutive_failures':counter[0]['count'] if counter else 0}
        if round:
            rows=self.store.batch([
              ("""INSERT INTO peeper_chat_faults(key,count,alerted,last_at) SELECT 'execution',1,0,? WHERE EXISTS
                (SELECT 1 FROM peeper_chat_rounds WHERE lease_token=? AND fault_counted=0)
                ON CONFLICT(key) DO UPDATE SET count=count+1,last_at=excluded.last_at""",(int(self.clock()),round['lease_token'])),
              ("UPDATE peeper_chat_rounds SET fault_counted=1 WHERE lease_token=?",(round['lease_token'],)),
              ("SELECT count,alerted FROM peeper_chat_faults WHERE key='execution'",()),
            ])[-1]
        else:
            rows=self.store.query("INSERT INTO peeper_chat_faults(key,count,alerted,last_at) VALUES('execution',1,0,?) ON CONFLICT(key) DO UPDATE SET count=count+1,last_at=excluded.last_at RETURNING count,alerted",(int(self.clock()),))
        alert=rows[0]['count']>=3 and not rows[0]['alerted']
        if alert:
            alert=bool(self.store.query("UPDATE peeper_chat_faults SET alerted=1 WHERE key='execution' AND alerted=0 RETURNING key",()))
        return {'ok':True,'alert_user':alert,'consecutive_failures':rows[0]['count']}

    def rpc(self, action, data):
        if action=='chat_doorbell_receipt': return self.receipt(data.get('lease_token'))
        if action=='chat_doorbell_begin': return self.begin()
        if action=='chat_doorbell_send': return self.send(data['event_id'],data['lease_token'],data['message'],data.get('reason_type'))
        if action=='chat_doorbell_silent': return self.silent(data['event_id'],data['lease_token'],data.get('reason','silent'))
        if action=='chat_doorbell_fault': return self.fault(data.get('lease_token'))
        if action=='chat_doorbell_complete': return self.complete(data.get('lease_token'))
        if action=='chat_doorbell_recorded':
            rows=self.store.query("UPDATE peeper_chat_messages SET contact_recorded=1 WHERE event_id=? AND status IN ('queued','delivered') RETURNING event_id",(data['event_id'],))
            return {'ok':bool(rows)}
        if action=='chat_doorbell_status':
            return {'ok':True,'messages':self.store.query('SELECT * FROM peeper_chat_messages ORDER BY created_at DESC LIMIT 10'),'draws':self.store.query('SELECT * FROM peeper_free_draws ORDER BY slot DESC LIMIT 5'),
                    'round_settlement_supported':True,'rounds':self.store.query('SELECT * FROM peeper_chat_rounds WHERE device_id=? ORDER BY started_at DESC LIMIT 10',(self.device,)),
                    'claims':self.store.query('SELECT c.* FROM peeper_chat_claims c JOIN peeper_chat_rounds r ON r.lease_token=c.lease_token WHERE r.device_id=? ORDER BY c.claimed_at DESC LIMIT 50',(self.device,))}
        if action=='chat_doorbell_activity':
            key=str(data['run_id'])
            if len(key)>120: raise ValueError('Invalid activity ID')
            now=int(self.clock()); event_id=self.free('activity:'+key,'free_activity',now,now+3600)
            lease=uuid.uuid4().hex
            rows=self.store.query("UPDATE doorbell_events SET status='processing',lease_token=?,lease_until=? WHERE event_id=? AND status='pending' AND notification_attempted_at IS NULL RETURNING event_id",(lease,now+600,event_id))
            return {'ok':True,'event_id':event_id,'lease_token':lease if rows else None,'duplicate':not bool(rows)}
        raise ValueError('Unknown doorbell operation')

"""Deterministic free-message planning and the existing Chat doorbell queue API."""
import json
import secrets
import threading
import time
import uuid
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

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
                              'type': 'free_message', 'action': reason, 'required': True}, ensure_ascii=False)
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
        # A new deployment or a delayed task catches up today's daily floor.
        sent = self.store.query("SELECT event_id FROM peeper_chat_messages WHERE created_at>=? AND reason IN ('daily_minimum','hourly_random','free_activity') AND status IN ('queued','delivered') LIMIT 1",
                                (int(local.replace(hour=0,minute=0,second=0,microsecond=0).timestamp()),))
        if not sent: self.free('daily:'+day,'daily_minimum',now,end)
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

    def begin(self):
        self.plan()
        now=int(self.clock()); lease=uuid.uuid4().hex
        result=self.store.batch([
          ("UPDATE doorbell_events SET status='expired',completed_at=?,outcome='stale' WHERE status IN ('pending','processing') AND expires_at<=? AND notification_attempted_at IS NULL",(now,now)),
          ("""UPDATE doorbell_events SET status='processing',lease_token=?,lease_until=?
            WHERE (channel_id,message_ts) IN (SELECT channel_id,message_ts FROM doorbell_events
            WHERE COALESCE(source_transport,'')!='autonomy' AND expires_at>? AND notification_attempted_at IS NULL AND (status='pending' OR (status='processing' AND lease_until<?))
            ORDER BY CASE WHEN source_transport='free' THEN 0 ELSE 1 END,created_at LIMIT 5)
            AND notification_attempted_at IS NULL AND (status='pending' OR (status='processing' AND lease_until<?)) RETURNING *""",(lease,now+600,now,now,now)),
        ])
        return {'ok':True,'lease_token':lease,'events':result[1], 'quiet_supported':False,
                'activity_opportunities':self.store.query("SELECT event_id,payload_json,occurred_at,expires_at FROM doorbell_events WHERE source_transport='autonomy' AND status='pending' AND expires_at>? ORDER BY occurred_at LIMIT 10", (now,))}

    def send(self, event_id, lease, message):
        if not isinstance(message,str) or not message.strip() or len(message)>4000: raise ValueError('Message required, maximum 4000 characters')
        now=int(self.clock()); command_id=str(uuid.uuid4())
        inserted=self.store.batch([
          ("""UPDATE doorbell_events SET status='sending',notification_attempted_at=? WHERE event_id=? AND lease_token=? AND lease_until>? AND status='processing' AND is_test=0 AND COALESCE(source_transport,'')!='autonomy' AND expires_at>? AND notification_attempted_at IS NULL RETURNING event_id""",(now,event_id,lease,now,now)),
          ("""INSERT INTO peeper_chat_messages(event_id,command_id,message,reason,created_at,status)
            SELECT event_id,?,?,CASE WHEN source_transport='free' THEN action ELSE 'event' END,?,'sending' FROM doorbell_events
            WHERE event_id=? AND lease_token=? AND status='sending' AND COALESCE(source_transport,'')!='autonomy' ON CONFLICT DO NOTHING RETURNING *""",(command_id,message,now,event_id,lease)),
        ])[1]
        if not inserted:
            existing=self.store.query('SELECT * FROM peeper_chat_messages WHERE event_id=?',(event_id,))
            return {'ok':bool(existing),'duplicate':bool(existing),'message':existing[0]['message'] if existing else None,'notification_queued':False,'contact_key':'peeper-doorbell:'+event_id}
        cmd={'id':command_id,'device_id':self.device,'action':'send_notification','app':'','package':'',
             'payload':{'title':'先生','message':message},'status':'pending','created_at':datetime.fromtimestamp(now,TZ).isoformat()}
        cmd.update(cmd['payload'])
        try:
            self.queue_command(cmd)
        except Exception:
            self.store.batch([("UPDATE peeper_chat_messages SET status='uncertain' WHERE event_id=?",(event_id,)),
              ("UPDATE doorbell_events SET status='uncertain',completed_at=?,outcome='notification_queue_uncertain' WHERE event_id=?",(now,event_id))])
            raise
        self.store.batch([("UPDATE peeper_chat_messages SET status='queued' WHERE event_id=? AND status='sending'",(event_id,)),
          ("UPDATE doorbell_events SET status='sent',completed_at=?,outcome='notification_queued' WHERE event_id=? AND lease_token=?",(now,event_id,lease))])
        return {'ok':True,'notification_queued':True,'command_id':command_id,'message':message,'contact_key':'peeper-doorbell:'+event_id,'reason_type':('free_activity' if inserted[0]['reason']=='free_activity' else 'free_chat') if event_id.startswith('free:') else 'other','quiet_supported':False}

    def silent(self, event_id, lease, reason):
        rows=self.store.query("UPDATE doorbell_events SET status='silent',completed_at=?,outcome=? WHERE event_id=? AND lease_token=? AND status='processing' AND notification_attempted_at IS NULL AND (COALESCE(source_transport,'')!='free' OR is_test=1) RETURNING event_id",(int(self.clock()),str(reason)[:250],event_id,lease))
        return {'ok':bool(rows),'settled':bool(rows)}

    def phone_report(self, command_id, ok, result):
        self.store.query('UPDATE peeper_chat_messages SET status=?,phone_result=? WHERE command_id=?',('delivered' if ok else 'failed',str(result)[:1000],command_id))

    def fault(self):
        rows=self.store.query("INSERT INTO peeper_chat_faults(key,count,alerted,last_at) VALUES('execution',1,0,?) ON CONFLICT(key) DO UPDATE SET count=count+1,last_at=excluded.last_at RETURNING count,alerted",(int(self.clock()),))
        alert=rows[0]['count']>=3 and not rows[0]['alerted']
        if alert:
            alert=bool(self.store.query("UPDATE peeper_chat_faults SET alerted=1 WHERE key='execution' AND alerted=0 RETURNING key",()))
        return {'ok':True,'alert_user':alert,'consecutive_failures':rows[0]['count']}

    def rpc(self, action, data):
        if action=='chat_doorbell_begin': return self.begin()
        if action=='chat_doorbell_send': return self.send(data['event_id'],data['lease_token'],data['message'])
        if action=='chat_doorbell_silent': return self.silent(data['event_id'],data['lease_token'],data.get('reason','silent'))
        if action=='chat_doorbell_fault': return self.fault()
        if action=='chat_doorbell_complete':
            self.store.query("UPDATE peeper_chat_faults SET count=0,alerted=0 WHERE key='execution'",())
            return {'ok':True}
        if action=='chat_doorbell_recorded':
            rows=self.store.query("UPDATE peeper_chat_messages SET contact_recorded=1 WHERE event_id=? AND status IN ('queued','delivered') RETURNING event_id",(data['event_id'],))
            return {'ok':bool(rows)}
        if action=='chat_doorbell_status':
            return {'ok':True,'messages':self.store.query('SELECT * FROM peeper_chat_messages ORDER BY created_at DESC LIMIT 10'),'draws':self.store.query('SELECT * FROM peeper_free_draws ORDER BY slot DESC LIMIT 5')}
        if action=='chat_doorbell_activity':
            key=str(data['run_id'])
            if len(key)>120: raise ValueError('Invalid activity ID')
            now=int(self.clock()); event_id=self.free('activity:'+key,'free_activity',now,now+3600)
            lease=uuid.uuid4().hex
            rows=self.store.query("UPDATE doorbell_events SET status='processing',lease_token=?,lease_until=? WHERE event_id=? AND status='pending' AND notification_attempted_at IS NULL RETURNING event_id",(lease,now+600,event_id))
            return {'ok':True,'event_id':event_id,'lease_token':lease if rows else None,'duplicate':not bool(rows)}
        raise ValueError('Unknown doorbell operation')

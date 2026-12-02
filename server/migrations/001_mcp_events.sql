CREATE TABLE IF NOT EXISTS doorbell_events (
 channel_id TEXT NOT NULL,message_ts TEXT NOT NULL,slack_event_id TEXT NOT NULL UNIQUE,
 event_id TEXT NOT NULL,event_type TEXT NOT NULL,action TEXT,late_night_stage TEXT,
 reminder_tone TEXT,session_minutes TEXT,occurred_at TEXT,created_at INTEGER NOT NULL DEFAULT (unixepoch()),
 expires_at INTEGER NOT NULL,status TEXT NOT NULL DEFAULT 'pending',lease_token TEXT,lease_until INTEGER,
 notification_attempted_at INTEGER,completed_at INTEGER,outcome TEXT,is_test INTEGER NOT NULL DEFAULT 0,
 PRIMARY KEY(channel_id,message_ts)
);
CREATE UNIQUE INDEX IF NOT EXISTS doorbell_unique_event_id ON doorbell_events(event_id);
CREATE TABLE IF NOT EXISTS peeper_event_subscriptions (
 id TEXT PRIMARY KEY,owner TEXT NOT NULL,arguments TEXT NOT NULL,url TEXT NOT NULL,secret TEXT NOT NULL,
 old_secret TEXT,rotate_until REAL NOT NULL DEFAULT 0,expires_at REAL NOT NULL,
 verified_at REAL NOT NULL,active INTEGER NOT NULL DEFAULT 1
);
CREATE TABLE IF NOT EXISTS peeper_event_deliveries (
 subscription_id TEXT NOT NULL,event_id TEXT NOT NULL,body TEXT NOT NULL,expires_at REAL NOT NULL,
 status TEXT NOT NULL DEFAULT 'pending',attempts INTEGER NOT NULL DEFAULT 0,next_at REAL NOT NULL,
 lease_token TEXT,lease_until REAL,last_result TEXT,PRIMARY KEY(subscription_id,event_id)
);
CREATE INDEX IF NOT EXISTS peeper_event_due ON peeper_event_deliveries(status,next_at);
CREATE TABLE IF NOT EXISTS peeper_oauth_used_codes (id TEXT PRIMARY KEY,expires_at INTEGER NOT NULL);

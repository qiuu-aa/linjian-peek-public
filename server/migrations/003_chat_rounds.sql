CREATE TABLE IF NOT EXISTS peeper_chat_rounds (
 lease_token TEXT PRIMARY KEY, device_id TEXT NOT NULL, started_at INTEGER NOT NULL, lease_until INTEGER NOT NULL,
 status TEXT NOT NULL DEFAULT 'open', completed_at INTEGER, error_code TEXT,
 completion_key TEXT, fault_counted INTEGER NOT NULL DEFAULT 0, completion_attempts INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS peeper_chat_claims (
 lease_token TEXT NOT NULL REFERENCES peeper_chat_rounds(lease_token), event_id TEXT NOT NULL,
 claimed_at INTEGER NOT NULL, event_expires_at INTEGER NOT NULL,
 decision_attempts INTEGER NOT NULL DEFAULT 0, last_action TEXT, last_result TEXT, last_attempt_at INTEGER,
 settled_status TEXT, PRIMARY KEY(lease_token,event_id)
);
CREATE INDEX IF NOT EXISTS peeper_chat_rounds_open ON peeper_chat_rounds(device_id,status,lease_until);

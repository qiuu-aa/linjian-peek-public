-- Run against the existing Palm MCP Events D1, never Pocket D1.
CREATE TABLE IF NOT EXISTS autonomy_wake_requests (
 request_id TEXT PRIMARY KEY, appointment_id TEXT NOT NULL, revision INTEGER NOT NULL,
 device_id TEXT NOT NULL, occurred_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
 is_test INTEGER NOT NULL DEFAULT 0 CHECK(is_test IN (0,1)),
 status TEXT NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','emitted','rejected')),
 event_id TEXT, error_code TEXT,
 UNIQUE(appointment_id,revision)
);

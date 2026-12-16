-- Upgrade an existing database created with the original NOT NULL trial column.
-- Run only once if the old schema was already applied.
PRAGMA foreign_keys=OFF;
ALTER TABLE installations RENAME TO installations_old;
CREATE TABLE installations (
  device_id TEXT PRIMARY KEY,
  trial_started_at TEXT,
  created_at TEXT NOT NULL
);
INSERT INTO installations (device_id, trial_started_at, created_at)
SELECT device_id, trial_started_at, created_at FROM installations_old;
DROP TABLE installations_old;
CREATE TABLE IF NOT EXISTS activation_attempts (
  ip_hash TEXT PRIMARY KEY,
  window_started_at TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  blocked_until TEXT
);
CREATE INDEX IF NOT EXISTS idx_activation_attempts_blocked ON activation_attempts(blocked_until);
PRAGMA foreign_keys=ON;

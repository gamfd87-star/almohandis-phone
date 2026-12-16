CREATE TABLE IF NOT EXISTS installations (
  device_id TEXT PRIMARY KEY,
  trial_started_at TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS licenses (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  code_hash TEXT NOT NULL UNIQUE,
  duration_days INTEGER NOT NULL CHECK(duration_days BETWEEN 1 AND 3650),
  device_id TEXT,
  activated_at TEXT,
  expires_at TEXT,
  revoked_at TEXT,
  note TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_licenses_device ON licenses(device_id);
CREATE INDEX IF NOT EXISTS idx_licenses_expiry ON licenses(expires_at);

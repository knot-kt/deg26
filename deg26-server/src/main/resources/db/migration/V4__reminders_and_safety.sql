CREATE TABLE IF NOT EXISTS campus_reminders (
    id VARCHAR(64) PRIMARY KEY,
    recipient_user_id VARCHAR(64) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    title VARCHAR(160) NOT NULL,
    body TEXT NOT NULL,
    pinned BOOLEAN NOT NULL DEFAULT FALSE,
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    target_json TEXT NOT NULL,
    created_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_campus_reminders_recipient
    ON campus_reminders (recipient_user_id, pinned DESC, created_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS campus_safety_reports (
    id VARCHAR(64) PRIMARY KEY,
    reporter_id VARCHAR(64) NOT NULL,
    target_kind VARCHAR(32) NOT NULL,
    target_id VARCHAR(64) NOT NULL,
    reason VARCHAR(32) NOT NULL,
    note TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    triage_summary TEXT NOT NULL,
    created_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_campus_safety_reports_reporter
    ON campus_safety_reports (reporter_id, created_at DESC);

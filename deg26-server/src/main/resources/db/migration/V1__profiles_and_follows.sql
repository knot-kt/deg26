CREATE TABLE IF NOT EXISTS campus_profiles (
    user_id VARCHAR(64) PRIMARY KEY,
    nickname VARCHAR(64) NOT NULL,
    avatar_label VARCHAR(16) NOT NULL,
    interests_json TEXT NOT NULL,
    anonymous_by_default BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS campus_follows (
    follower_id VARCHAR(64) NOT NULL,
    followee_id VARCHAR(64) NOT NULL,
    created_at BIGINT NOT NULL,
    PRIMARY KEY (follower_id, followee_id)
);

CREATE INDEX IF NOT EXISTS idx_campus_follows_followee
    ON campus_follows (followee_id);

CREATE TABLE IF NOT EXISTS campus_blocks (
    blocker_id VARCHAR(64) NOT NULL,
    blocked_id VARCHAR(64) NOT NULL,
    created_at BIGINT NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id)
);

CREATE INDEX IF NOT EXISTS idx_campus_blocks_blocked
    ON campus_blocks (blocked_id);

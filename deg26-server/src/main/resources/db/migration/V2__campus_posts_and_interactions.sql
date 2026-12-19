CREATE TABLE IF NOT EXISTS campus_posts (
    id VARCHAR(64) PRIMARY KEY,
    author_id VARCHAR(64) NOT NULL,
    client_mutation_id VARCHAR(128) NOT NULL,
    topic VARCHAR(32) NOT NULL,
    content TEXT NOT NULL,
    anonymous BOOLEAN NOT NULL DEFAULT FALSE,
    used_item_json TEXT,
    media_json TEXT NOT NULL,
    inferred_tags_json TEXT NOT NULL,
    campus_zone VARCHAR(128),
    created_at BIGINT NOT NULL,
    UNIQUE (author_id, client_mutation_id)
);

CREATE INDEX IF NOT EXISTS idx_campus_posts_feed
    ON campus_posts (created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_campus_posts_topic_feed
    ON campus_posts (topic, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_campus_posts_author_feed
    ON campus_posts (author_id, created_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS campus_post_likes (
    post_id VARCHAR(64) NOT NULL,
    user_id VARCHAR(64) NOT NULL,
    created_at BIGINT NOT NULL,
    PRIMARY KEY (post_id, user_id),
    FOREIGN KEY (post_id) REFERENCES campus_posts(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS campus_comments (
    id VARCHAR(64) PRIMARY KEY,
    post_id VARCHAR(64) NOT NULL,
    author_id VARCHAR(64) NOT NULL,
    author_alias VARCHAR(64) NOT NULL,
    anonymous BOOLEAN NOT NULL DEFAULT FALSE,
    content TEXT NOT NULL,
    created_at BIGINT NOT NULL,
    FOREIGN KEY (post_id) REFERENCES campus_posts(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_campus_comments_post_created
    ON campus_comments (post_id, created_at ASC, id ASC);

CREATE TABLE IF NOT EXISTS campus_conversations (
    id VARCHAR(64) PRIMARY KEY,
    kind VARCHAR(16) NOT NULL,
    title VARCHAR(128) NOT NULL,
    avatar_label VARCHAR(16) NOT NULL,
    owner_id VARCHAR(64),
    max_members INT NOT NULL DEFAULT 20,
    created_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS campus_conversation_members (
    conversation_id VARCHAR(64) NOT NULL,
    user_id VARCHAR(64) NOT NULL,
    nickname VARCHAR(64) NOT NULL,
    avatar_label VARCHAR(16) NOT NULL,
    is_owner BOOLEAN NOT NULL DEFAULT FALSE,
    muted BOOLEAN NOT NULL DEFAULT FALSE,
    last_read_at BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (conversation_id, user_id),
    FOREIGN KEY (conversation_id) REFERENCES campus_conversations(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_campus_conv_members_user
    ON campus_conversation_members (user_id);

CREATE TABLE IF NOT EXISTS campus_message_requests (
    id VARCHAR(64) PRIMARY KEY,
    sender_id VARCHAR(64) NOT NULL,
    recipient_id VARCHAR(64) NOT NULL,
    sender_nickname VARCHAR(64) NOT NULL,
    sender_avatar_label VARCHAR(16) NOT NULL,
    context_label VARCHAR(128) NOT NULL,
    greeting TEXT NOT NULL,
    created_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_campus_msg_requests_recipient
    ON campus_message_requests (recipient_id, created_at DESC);

CREATE TABLE IF NOT EXISTS campus_chat_messages (
    id VARCHAR(64) PRIMARY KEY,
    conversation_id VARCHAR(64) NOT NULL,
    client_message_id VARCHAR(128) NOT NULL,
    sender_id VARCHAR(64) NOT NULL,
    sender_nickname VARCHAR(64) NOT NULL,
    content TEXT NOT NULL,
    media_json TEXT NOT NULL,
    created_at BIGINT NOT NULL,
    UNIQUE (conversation_id, client_message_id),
    FOREIGN KEY (conversation_id) REFERENCES campus_conversations(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_campus_chat_messages_conv_created
    ON campus_chat_messages (conversation_id, created_at DESC, id DESC);

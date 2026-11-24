CREATE TABLE IF NOT EXISTS ic_group_user (
    id VARCHAR(36) PRIMARY KEY,
    username VARCHAR(32) NOT NULL UNIQUE,
    display_name VARCHAR(40) NOT NULL,
    password_hash VARCHAR(256) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS ic_chat_group (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(80) NOT NULL,
    announcement VARCHAR(2000) NOT NULL DEFAULT '',
    owner_id VARCHAR(36) NOT NULL REFERENCES ic_group_user(id),
    invite_code VARCHAR(64) NOT NULL UNIQUE,
    bot_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    next_seq BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS ic_group_member (
    group_id VARCHAR(36) NOT NULL REFERENCES ic_chat_group(id),
    user_id VARCHAR(36) NOT NULL REFERENCES ic_group_user(id),
    role VARCHAR(16) NOT NULL,
    last_read_seq BIGINT NOT NULL DEFAULT 0,
    joined_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (group_id, user_id)
);

CREATE TABLE IF NOT EXISTS ic_group_message (
    id VARCHAR(36) PRIMARY KEY,
    group_id VARCHAR(36) NOT NULL REFERENCES ic_chat_group(id),
    seq BIGINT NOT NULL,
    sender_id VARCHAR(36) REFERENCES ic_group_user(id),
    sender_name VARCHAR(40) NOT NULL,
    sender_type VARCHAR(16) NOT NULL,
    content TEXT NOT NULL,
    client_request_id VARCHAR(64) NOT NULL,
    mentions_bot BOOLEAN NOT NULL DEFAULT FALSE,
    sources TEXT NOT NULL DEFAULT '[]',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (group_id, seq),
    UNIQUE (group_id, sender_id, client_request_id)
);
CREATE INDEX IF NOT EXISTS idx_ic_message_group_seq ON ic_group_message(group_id, seq);

CREATE TABLE IF NOT EXISTS ic_group_ai_task (
    id VARCHAR(36) PRIMARY KEY,
    group_id VARCHAR(36) NOT NULL REFERENCES ic_chat_group(id),
    user_id VARCHAR(36) NOT NULL REFERENCES ic_group_user(id),
    task_type VARCHAR(24) NOT NULL,
    status VARCHAR(16) NOT NULL,
    source_message_id VARCHAR(36) UNIQUE REFERENCES ic_group_message(id),
    from_seq BIGINT NOT NULL,
    to_seq BIGINT NOT NULL,
    result TEXT,
    error_message VARCHAR(500),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ic_task_pending ON ic_group_ai_task(status, created_at);

CREATE TABLE IF NOT EXISTS ic_group_todo (
    id VARCHAR(36) PRIMARY KEY,
    group_id VARCHAR(36) NOT NULL REFERENCES ic_chat_group(id),
    title VARCHAR(500) NOT NULL,
    assignee_id VARCHAR(36) REFERENCES ic_group_user(id),
    due_at TIMESTAMP WITH TIME ZONE,
    status VARCHAR(16) NOT NULL,
    created_by VARCHAR(36) NOT NULL REFERENCES ic_group_user(id),
    source_message_ids TEXT NOT NULL DEFAULT '[]',
    source_draft_id VARCHAR(80) UNIQUE,
    fingerprint VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (group_id, fingerprint)
);

CREATE TABLE IF NOT EXISTS ic_group_file (
    id VARCHAR(36) PRIMARY KEY,
    group_id VARCHAR(36) NOT NULL REFERENCES ic_chat_group(id),
    uploaded_by VARCHAR(36) NOT NULL REFERENCES ic_group_user(id),
    name VARCHAR(200) NOT NULL,
    storage_name VARCHAR(80) NOT NULL,
    content_type VARCHAR(120) NOT NULL,
    size_bytes BIGINT NOT NULL,
    version INTEGER NOT NULL DEFAULT 1,
    status VARCHAR(16) NOT NULL,
    error_message VARCHAR(500),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    deleted_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX IF NOT EXISTS idx_ic_file_group ON ic_group_file(group_id, deleted_at);

CREATE TABLE IF NOT EXISTS ic_rag_document_version (
    document_key VARCHAR(64) PRIMARY KEY,
    content_hash VARCHAR(64) NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

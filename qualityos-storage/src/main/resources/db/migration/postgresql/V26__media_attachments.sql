-- V26: PRD-Q04 受管媒体附件（多模态图片）元数据表（PostgreSQL 档）。
-- 与 sqlite/V26__media_attachments.sql 语义同构，但时间列必须是 TIMESTAMPTZ（严禁 BIGINT 存时间戳），
-- session_id 用 VARCHAR(255) 与既有会话列宽一致。

CREATE TABLE IF NOT EXISTS media_attachments (
    media_id           VARCHAR(64)  PRIMARY KEY,
    project_id         VARCHAR(64)  NOT NULL DEFAULT 'default',
    env                VARCHAR(64)  NOT NULL DEFAULT 'local',
    session_id         VARCHAR(255),
    run_id             VARCHAR(128),
    owner_principal_id VARCHAR(128),
    mime_type          VARCHAR(64)  NOT NULL,
    size_bytes         BIGINT       NOT NULL,
    sha256             VARCHAR(64)  NOT NULL,
    storage_key        VARCHAR(512) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_media_attachments_project_env
    ON media_attachments (project_id, env, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_media_attachments_session ON media_attachments (session_id);
CREATE INDEX IF NOT EXISTS idx_media_attachments_run ON media_attachments (run_id);

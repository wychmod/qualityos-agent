-- V26: PRD-Q04 受管媒体附件（多模态图片）元数据表（SQLite 档）。
-- 铁律：二进制字节只落工作区 <workspace>/media/<projectId>/<env>/，本表只存轻量元数据；
-- sessions.messages_json / tool_invocations.result_json 只出现 media_id，绝不出现 Base64 原文。
-- 时间列按本档既有口径用 INTEGER（epoch 毫秒），由 JPA 的 Instant 映射读写；
-- 时间戳严禁用 BIGINT 存文本或以 TEXT 存 ISO 串，否则读写两侧格式必然不一致。
--
-- detail_level / alt_text 就地建在 V26 内，不再拆 V27：Q04 尚未合并时两列与建表属同一次交付，
-- 拆版本只会白占一个号——而 V27 已被 Q05（070-async-long-run-webhook）预留为
-- V27__async_runs_webhooks_and_evidence.sql，重复占用会让 Q05 实施时 Flyway 校验直接失败。

CREATE TABLE IF NOT EXISTS media_attachments (
    media_id           TEXT    PRIMARY KEY,
    project_id         TEXT    NOT NULL DEFAULT 'default',
    env                TEXT    NOT NULL DEFAULT 'local',
    session_id         TEXT,
    run_id             TEXT,
    owner_principal_id TEXT,
    mime_type          TEXT    NOT NULL,
    size_bytes         INTEGER NOT NULL,
    sha256             TEXT    NOT NULL,
    storage_key        TEXT    NOT NULL,
    -- 上传时指定的精细化档位（low | auto | high）与替代文本；缺省 auto / 空串。
    detail_level       TEXT    NOT NULL DEFAULT 'auto',
    alt_text           TEXT    NOT NULL DEFAULT '',
    created_at         INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_media_attachments_project_env
    ON media_attachments (project_id, env, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_media_attachments_session ON media_attachments (session_id);
CREATE INDEX IF NOT EXISTS idx_media_attachments_run ON media_attachments (run_id);

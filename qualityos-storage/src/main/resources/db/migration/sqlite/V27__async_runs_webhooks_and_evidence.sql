-- V27: PRD-Q05 异步长运行、签名 Webhook 回调与永久测试证据（SQLite 档）。
-- 铁律：
--   ① 时间列按本档既有口径用 INTEGER（epoch 毫秒），由 JPA 的 Instant 映射读写；严禁用 TEXT 存 ISO 串，
--      否则读写两侧格式必然不一致（与 V1–V26 同口径）。
--   ② 幂等键的唯一性靠「带 WHERE 的部分唯一索引」：idempotency_key 为 NULL 的同步历史行不参与唯一约束，
--      否则同一项目里第二条同步运行就会撞索引。
--   ③ retention_mode 是强制保护列：TEST_EVIDENCE 一律 PERMANENT，任何清理路径都不得删除。

ALTER TABLE runs ADD COLUMN idempotency_key TEXT;
ALTER TABLE runs ADD COLUMN request_hash TEXT;
ALTER TABLE runs ADD COLUMN callback_url TEXT;
-- 受理期校验过的 X-Callback-* 头（JSON 对象）：随行持久化，重启后的补偿也能按原样投递。
ALTER TABLE runs ADD COLUMN callback_headers_json TEXT;
ALTER TABLE runs ADD COLUMN external_ref TEXT;
ALTER TABLE runs ADD COLUMN heartbeat_at INTEGER;
ALTER TABLE runs ADD COLUMN timeout_seconds INTEGER NOT NULL DEFAULT 60;
ALTER TABLE runs ADD COLUMN max_iterations INTEGER NOT NULL DEFAULT 10;

CREATE UNIQUE INDEX IF NOT EXISTS uk_runs_project_env_idempotency
    ON runs (project_id, env, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_runs_status_heartbeat
    ON runs (status, heartbeat_at);

ALTER TABLE temporary_artifacts ADD COLUMN retention_mode TEXT NOT NULL DEFAULT 'TEMPORARY';
CREATE INDEX IF NOT EXISTS idx_temporary_artifacts_retention_mode
    ON temporary_artifacts (retention_mode);

CREATE TABLE IF NOT EXISTS run_webhook_deliveries (
    delivery_id      TEXT    PRIMARY KEY,
    run_id           TEXT    NOT NULL UNIQUE,
    project_id       TEXT    NOT NULL DEFAULT 'default',
    env              TEXT    NOT NULL DEFAULT 'local',
    callback_url     TEXT    NOT NULL,
    headers_json     TEXT,
    payload_json     TEXT    NOT NULL,
    status           TEXT    NOT NULL,
    attempt_count    INTEGER NOT NULL DEFAULT 0,
    max_attempts     INTEGER NOT NULL DEFAULT 5,
    next_retry_at    INTEGER,
    last_http_status INTEGER,
    last_error       TEXT,
    created_at       INTEGER NOT NULL,
    updated_at       INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_poll
    ON run_webhook_deliveries (status, next_retry_at);
CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_scope
    ON run_webhook_deliveries (project_id, env, created_at DESC);

CREATE TABLE IF NOT EXISTS test_evidences (
    evidence_id      TEXT    PRIMARY KEY,
    artifact_id      TEXT    NOT NULL UNIQUE,
    project_id       TEXT    NOT NULL DEFAULT 'default',
    env              TEXT    NOT NULL DEFAULT 'local',
    run_id           TEXT,
    build_id         TEXT,
    case_id          TEXT,
    evidence_type    TEXT    NOT NULL,
    mime_type        TEXT    NOT NULL,
    size_bytes       INTEGER NOT NULL,
    sha256           TEXT    NOT NULL,
    storage_backend  TEXT    NOT NULL,
    blob_key         TEXT    NOT NULL,
    created_at       INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_test_evidences_build ON test_evidences (project_id, env, build_id);
CREATE INDEX IF NOT EXISTS idx_test_evidences_project_env_run ON test_evidences (project_id, env, run_id);
CREATE INDEX IF NOT EXISTS idx_test_evidences_case ON test_evidences (project_id, env, case_id);

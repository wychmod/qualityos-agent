-- V27: PRD-Q05 异步长运行、签名 Webhook 回调与永久测试证据（PostgreSQL 档）。
-- 铁律：
--   ① application.yaml 设 hibernate.type.preferred_instant_jdbc_type: TIMESTAMP，
--      因此**所有 Instant 列必须是 TIMESTAMPTZ**（heartbeat_at / next_retry_at / created_at / updated_at）；
--      绝不能用 BIGINT 存时间（读写两侧口径不一致，Hibernate 会按 Timestamp 绑定而库里是长整型）。
--      BIGINT 只允许出现在字节数（size_bytes）上。
--   ② 幂等键的唯一性靠「带 WHERE 的部分唯一索引」，同步历史行的 NULL 不参与唯一约束。
--   ③ retention_mode 是强制保护列：TEST_EVIDENCE 一律 PERMANENT，任何清理路径都不得删除。

ALTER TABLE runs ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(128);
ALTER TABLE runs ADD COLUMN IF NOT EXISTS request_hash VARCHAR(64);
ALTER TABLE runs ADD COLUMN IF NOT EXISTS callback_url TEXT;
-- 受理期校验过的 X-Callback-* 头（JSON 对象）：随行持久化，重启后的补偿也能按原样投递。
ALTER TABLE runs ADD COLUMN IF NOT EXISTS callback_headers_json TEXT;
ALTER TABLE runs ADD COLUMN IF NOT EXISTS external_ref VARCHAR(255);
ALTER TABLE runs ADD COLUMN IF NOT EXISTS heartbeat_at TIMESTAMPTZ;
ALTER TABLE runs ADD COLUMN IF NOT EXISTS timeout_seconds INTEGER NOT NULL DEFAULT 60;
ALTER TABLE runs ADD COLUMN IF NOT EXISTS max_iterations INTEGER NOT NULL DEFAULT 10;

CREATE UNIQUE INDEX IF NOT EXISTS uk_runs_project_env_idempotency
    ON runs (project_id, env, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_runs_status_heartbeat
    ON runs (status, heartbeat_at);

ALTER TABLE temporary_artifacts
    ADD COLUMN IF NOT EXISTS retention_mode VARCHAR(32) NOT NULL DEFAULT 'TEMPORARY';
CREATE INDEX IF NOT EXISTS idx_temporary_artifacts_retention_mode
    ON temporary_artifacts (retention_mode);

CREATE TABLE IF NOT EXISTS run_webhook_deliveries (
    delivery_id      VARCHAR(64)  PRIMARY KEY,
    run_id           VARCHAR(64)  NOT NULL UNIQUE,
    project_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
    env              VARCHAR(32)  NOT NULL DEFAULT 'local',
    callback_url     TEXT         NOT NULL,
    headers_json     TEXT,
    payload_json     TEXT         NOT NULL,
    status           VARCHAR(32)  NOT NULL,
    attempt_count    INTEGER      NOT NULL DEFAULT 0,
    max_attempts     INTEGER      NOT NULL DEFAULT 5,
    next_retry_at    TIMESTAMPTZ,
    last_http_status INTEGER,
    last_error       TEXT,
    created_at       TIMESTAMPTZ  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_poll
    ON run_webhook_deliveries (status, next_retry_at);
CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_scope
    ON run_webhook_deliveries (project_id, env, created_at DESC);

CREATE TABLE IF NOT EXISTS test_evidences (
    evidence_id      VARCHAR(64)  PRIMARY KEY,
    artifact_id      VARCHAR(64)  NOT NULL UNIQUE,
    project_id       VARCHAR(64)  NOT NULL DEFAULT 'default',
    env              VARCHAR(32)  NOT NULL DEFAULT 'local',
    run_id           VARCHAR(64),
    build_id         VARCHAR(128),
    case_id          VARCHAR(128),
    evidence_type    VARCHAR(32)  NOT NULL,
    mime_type        VARCHAR(128) NOT NULL,
    size_bytes       BIGINT       NOT NULL,
    sha256           VARCHAR(64)  NOT NULL,
    storage_backend  VARCHAR(32)  NOT NULL,
    blob_key         TEXT         NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_test_evidences_build ON test_evidences (project_id, env, build_id);
CREATE INDEX IF NOT EXISTS idx_test_evidences_project_env_run ON test_evidences (project_id, env, run_id);
CREATE INDEX IF NOT EXISTS idx_test_evidences_case ON test_evidences (project_id, env, case_id);

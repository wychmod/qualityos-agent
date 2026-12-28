# Data Model: PRD-Q05 (`070-async-long-run-webhook`)

## 1. Database Schema — Dual-Track Flyway `V27__async_runs_webhooks_and_evidence.sql`

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V27__async_runs_webhooks_and_evidence.sql`)
```sql
ALTER TABLE runs ADD COLUMN idempotency_key TEXT;
ALTER TABLE runs ADD COLUMN request_hash TEXT;
ALTER TABLE runs ADD COLUMN callback_url TEXT;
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
```

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V27__async_runs_webhooks_and_evidence.sql`)
> **Critical JDBC Rule**: `application.yaml` sets `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`. All JPA `Instant` columns (`heartbeat_at`, `next_retry_at`, `created_at`, `updated_at`) MUST be **`TIMESTAMPTZ`** on PostgreSQL (NEVER `BIGINT`). Only numeric byte counts (`size_bytes`) use `BIGINT`.

```sql
ALTER TABLE runs ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(128);
ALTER TABLE runs ADD COLUMN IF NOT EXISTS request_hash VARCHAR(64);
ALTER TABLE runs ADD COLUMN IF NOT EXISTS callback_url TEXT;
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
```

## 2. State Transitions

### `WebhookDeliveryStatus`
`PENDING | RETRYING` -> `DISPATCHING` (atomic CAS claim with lease `next_retry_at = now + leaseDuration` before outbound HTTP)
`DISPATCHING` -> `DELIVERED` (HTTP 2xx)
`DISPATCHING` -> `RETRYING` (non-2xx non-3xx / network timeout & `attempt_count < max_attempts`)
`DISPATCHING` -> `DEAD_LETTER` (`attempt_count >= max_attempts`)
`DISPATCHING` -> `FAILED_SANDBOX` (`WebhookUrlValidator` sandbox deny or any HTTP `3xx` under `Redirect.NEVER`)
`DEAD_LETTER | FAILED_SANDBOX` -> `PENDING` (manual `/replay`, resets `attempt_count = 0` after re-validating `WebhookUrlValidator`)

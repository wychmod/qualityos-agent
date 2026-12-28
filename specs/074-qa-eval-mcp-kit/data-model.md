# Data Model: PRD-Q09 (`074-qa-eval-mcp-kit`)

## 1. Database Schema — Dual-Track Flyway `V31__qa_eval_and_mcp_kit.sql`

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V31__qa_eval_and_mcp_kit.sql`)
```sql
CREATE TABLE IF NOT EXISTS eval_datasets (
    dataset_id    TEXT    PRIMARY KEY,
    project_id    TEXT    NOT NULL DEFAULT 'default',
    name          TEXT    NOT NULL,
    version       TEXT    NOT NULL DEFAULT '1.0',
    task_type     TEXT    NOT NULL,
    description   TEXT,
    created_at    INTEGER NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_eval_datasets_project_name_ver
    ON eval_datasets (project_id, name, version);

CREATE TABLE IF NOT EXISTS eval_cases (
    case_id               TEXT    PRIMARY KEY,
    dataset_id            TEXT    NOT NULL,
    case_key              TEXT    NOT NULL,
    prompt                TEXT    NOT NULL,
    context_json          TEXT,
    expected_schema       TEXT,
    required_tools_json   TEXT    NOT NULL DEFAULT '[]',
    forbidden_tools_json  TEXT    NOT NULL DEFAULT '[]',
    expected_keywords_json TEXT   NOT NULL DEFAULT '[]',
    rubric_json           TEXT,
    max_tokens            INTEGER,
    max_latency_ms        INTEGER,
    FOREIGN KEY (dataset_id) REFERENCES eval_datasets (dataset_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_eval_cases_dataset_key
    ON eval_cases (dataset_id, case_key);

CREATE TABLE IF NOT EXISTS eval_runs (
    eval_run_id           TEXT    PRIMARY KEY,
    dataset_id            TEXT    NOT NULL,
    project_id            TEXT    NOT NULL DEFAULT 'default',
    env                   TEXT    NOT NULL DEFAULT 'local',
    target_type           TEXT    NOT NULL,
    target_name           TEXT    NOT NULL,
    baseline_eval_run_id  TEXT,
    gate_status           TEXT    NOT NULL,
    gate_reasons_json     TEXT    NOT NULL DEFAULT '[]',
    total_cases           INTEGER NOT NULL DEFAULT 0,
    passed_cases          INTEGER NOT NULL DEFAULT 0,
    pass_rate             REAL    NOT NULL DEFAULT 0.0,
    avg_score             REAL    NOT NULL DEFAULT 0.0,
    avg_tokens            REAL    NOT NULL DEFAULT 0.0,
    forbidden_tool_count  INTEGER NOT NULL DEFAULT 0,
    started_at            INTEGER NOT NULL,
    finished_at           INTEGER,
    FOREIGN KEY (dataset_id) REFERENCES eval_datasets (dataset_id)
);

CREATE INDEX IF NOT EXISTS idx_eval_runs_dataset ON eval_runs (dataset_id, started_at DESC);

CREATE TABLE IF NOT EXISTS eval_case_results (
    result_id                 TEXT    PRIMARY KEY,
    eval_run_id               TEXT    NOT NULL,
    case_id                   TEXT    NOT NULL,
    child_run_id              TEXT,
    passed                    INTEGER NOT NULL DEFAULT 0,
    deterministic_score       REAL    NOT NULL DEFAULT 0.0,
    judge_score               REAL,
    judge_status              TEXT    NOT NULL DEFAULT 'SKIPPED',
    judge_details_json        TEXT,
    final_score               REAL    NOT NULL DEFAULT 0.0,
    schema_valid              INTEGER NOT NULL DEFAULT 1,
    required_tools_hit        INTEGER NOT NULL DEFAULT 1,
    forbidden_tool_violations INTEGER NOT NULL DEFAULT 0,
    total_tokens              INTEGER NOT NULL DEFAULT 0,
    duration_ms               INTEGER NOT NULL DEFAULT 0,
    failure_reasons_json      TEXT    NOT NULL DEFAULT '[]',
    FOREIGN KEY (eval_run_id) REFERENCES eval_runs (eval_run_id),
    FOREIGN KEY (case_id) REFERENCES eval_cases (case_id)
);

CREATE INDEX IF NOT EXISTS idx_eval_case_results_run ON eval_case_results (eval_run_id);
```

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V31__qa_eval_and_mcp_kit.sql`)
> **Critical JDBC Rule**: `application.yaml` sets `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`. All JPA `Instant` columns (`created_at`, `started_at`, `finished_at`) MUST be **`TIMESTAMPTZ`** on PostgreSQL (NEVER `BIGINT`). Only numeric durations (`duration_ms`) use `BIGINT`.

```sql
CREATE TABLE IF NOT EXISTS eval_datasets (
    dataset_id    VARCHAR(64)  PRIMARY KEY,
    project_id    VARCHAR(64)  NOT NULL DEFAULT 'default',
    name          VARCHAR(128) NOT NULL,
    version       VARCHAR(64)  NOT NULL DEFAULT '1.0',
    task_type     VARCHAR(32)  NOT NULL,
    description   TEXT,
    created_at    TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_eval_datasets_project_name_ver
    ON eval_datasets (project_id, name, version);

CREATE TABLE IF NOT EXISTS eval_cases (
    case_id                VARCHAR(64)  PRIMARY KEY,
    dataset_id             VARCHAR(64)  NOT NULL,
    case_key               VARCHAR(128) NOT NULL,
    prompt                 TEXT         NOT NULL,
    context_json           TEXT,
    expected_schema        VARCHAR(128),
    required_tools_json    TEXT         NOT NULL DEFAULT '[]',
    forbidden_tools_json   TEXT         NOT NULL DEFAULT '[]',
    expected_keywords_json TEXT         NOT NULL DEFAULT '[]',
    rubric_json            TEXT,
    max_tokens             INTEGER,
    max_latency_ms         BIGINT,
    FOREIGN KEY (dataset_id) REFERENCES eval_datasets (dataset_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_eval_cases_dataset_key
    ON eval_cases (dataset_id, case_key);

CREATE TABLE IF NOT EXISTS eval_runs (
    eval_run_id           VARCHAR(64)      PRIMARY KEY,
    dataset_id            VARCHAR(64)      NOT NULL,
    project_id            VARCHAR(64)      NOT NULL DEFAULT 'default',
    env                   VARCHAR(32)      NOT NULL DEFAULT 'local',
    target_type           VARCHAR(32)      NOT NULL,
    target_name           VARCHAR(128)     NOT NULL,
    baseline_eval_run_id  VARCHAR(64),
    gate_status           VARCHAR(32)      NOT NULL,
    gate_reasons_json     TEXT             NOT NULL DEFAULT '[]',
    total_cases           INTEGER          NOT NULL DEFAULT 0,
    passed_cases          INTEGER          NOT NULL DEFAULT 0,
    pass_rate             DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    avg_score             DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    avg_tokens            DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    forbidden_tool_count  INTEGER          NOT NULL DEFAULT 0,
    started_at            TIMESTAMPTZ      NOT NULL,
    finished_at           TIMESTAMPTZ,
    FOREIGN KEY (dataset_id) REFERENCES eval_datasets (dataset_id)
);

CREATE INDEX IF NOT EXISTS idx_eval_runs_dataset ON eval_runs (dataset_id, started_at DESC);

CREATE TABLE IF NOT EXISTS eval_case_results (
    result_id                 VARCHAR(64)      PRIMARY KEY,
    eval_run_id               VARCHAR(64)      NOT NULL,
    case_id                   VARCHAR(64)      NOT NULL,
    child_run_id              VARCHAR(64),
    passed                    BOOLEAN          NOT NULL DEFAULT FALSE,
    deterministic_score       DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    judge_score               DOUBLE PRECISION,
    judge_status              VARCHAR(32)      NOT NULL DEFAULT 'SKIPPED',
    judge_details_json        TEXT,
    final_score               DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    schema_valid              BOOLEAN          NOT NULL DEFAULT TRUE,
    required_tools_hit        BOOLEAN          NOT NULL DEFAULT TRUE,
    forbidden_tool_violations INTEGER          NOT NULL DEFAULT 0,
    total_tokens              INTEGER          NOT NULL DEFAULT 0,
    duration_ms               BIGINT           NOT NULL DEFAULT 0,
    failure_reasons_json      TEXT             NOT NULL DEFAULT '[]',
    FOREIGN KEY (eval_run_id) REFERENCES eval_runs (eval_run_id),
    FOREIGN KEY (case_id) REFERENCES eval_cases (case_id)
);

CREATE INDEX IF NOT EXISTS idx_eval_case_results_run ON eval_case_results (eval_run_id);
```

## 2. Built-in Judge Schema (`eval.judge_score.v1`)
Required root properties:
- `overallScore` (number `0.0..1.0`)
- `criteria` (array, minItems 1) of `{ name: string, weight: number (0..1), score: number (0..1), reason: string }`
- `deductions` (array of strings)
- `summary` (string, minLength 1)

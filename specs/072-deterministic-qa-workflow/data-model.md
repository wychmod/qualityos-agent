# Data Model: PRD-Q07 (`072-deterministic-qa-workflow`)

## 1. Database Schema — Dual-Track Flyway `V29__qa_workflows.sql`

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V29__qa_workflows.sql`)
```sql
CREATE TABLE IF NOT EXISTS workflow_definitions (
    id               TEXT    PRIMARY KEY,
    project_id       TEXT    NOT NULL DEFAULT 'default',
    name             TEXT    NOT NULL,
    version          INTEGER NOT NULL DEFAULT 1,
    definition_yaml  TEXT    NOT NULL,
    builtin          INTEGER NOT NULL DEFAULT 0,
    created_at       INTEGER NOT NULL,
    updated_at       INTEGER NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_workflow_definitions_project_name_ver
    ON workflow_definitions (project_id, name, version);

CREATE TABLE IF NOT EXISTS workflow_runs (
    workflow_run_id    TEXT    PRIMARY KEY,
    workflow_name      TEXT    NOT NULL,
    workflow_version   INTEGER NOT NULL,
    project_id         TEXT    NOT NULL DEFAULT 'default',
    env                TEXT    NOT NULL DEFAULT 'local',
    trace_id           TEXT    NOT NULL,
    status             TEXT    NOT NULL,
    stop_reason        TEXT,
    vars_json          TEXT,
    output_json        TEXT,
    callback_url       TEXT,
    max_total_tokens   INTEGER,
    max_timeout_sec    INTEGER,
    prompt_tokens      INTEGER NOT NULL DEFAULT 0,
    completion_tokens  INTEGER NOT NULL DEFAULT 0,
    cache_read_tokens  INTEGER NOT NULL DEFAULT 0,
    started_at         INTEGER NOT NULL,
    finished_at        INTEGER
);

CREATE INDEX IF NOT EXISTS idx_workflow_runs_project_env ON workflow_runs (project_id, env, started_at DESC);
CREATE INDEX IF NOT EXISTS idx_workflow_runs_trace ON workflow_runs (trace_id);

CREATE TABLE IF NOT EXISTS workflow_node_executions (
    execution_id       TEXT    PRIMARY KEY,
    workflow_run_id    TEXT    NOT NULL,
    node_id            TEXT    NOT NULL,
    node_type          TEXT    NOT NULL,
    attempt            INTEGER NOT NULL DEFAULT 1,
    status             TEXT    NOT NULL,
    child_run_id       TEXT,
    input_json         TEXT,
    output_json        TEXT,
    error_message      TEXT,
    prompt_tokens      INTEGER NOT NULL DEFAULT 0,
    completion_tokens  INTEGER NOT NULL DEFAULT 0,
    cache_read_tokens  INTEGER NOT NULL DEFAULT 0,
    duration_ms        INTEGER NOT NULL DEFAULT 0,
    started_at         INTEGER NOT NULL,
    finished_at        INTEGER,
    FOREIGN KEY (workflow_run_id) REFERENCES workflow_runs (workflow_run_id)
);

CREATE INDEX IF NOT EXISTS idx_workflow_nodes_run ON workflow_node_executions (workflow_run_id, started_at ASC);
CREATE UNIQUE INDEX IF NOT EXISTS uk_workflow_nodes_run_node_attempt
    ON workflow_node_executions (workflow_run_id, node_id, attempt);
```

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V29__qa_workflows.sql`)
Equivalent `CREATE TABLE IF NOT EXISTS` with `VARCHAR(...)`, `TEXT`, `BOOLEAN` (for `builtin`), `INTEGER`, `BIGINT`, and matching indexes & foreign key.

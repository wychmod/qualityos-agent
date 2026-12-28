# Data Model: PRD-Q02 (`067-dual-mode-project-isolation`)

## 1. Domain Value Objects & Enums (`qualityos-core`)

### `AgentMode` (`com.qualityos.core.profile.AgentMode`)
- Values: `QA`, `GENERAL`
- Default when omitted in `AGENT.md`: `GENERAL`
- Parsing rule: ASCII case-insensitive (`"qa"` -> `QA`, `"general"` -> `GENERAL`); any other non-blank string throws `IllegalArgumentException` (fail-fast in `AgentLoader`).

### `ProjectContext` (`com.qualityos.core.project.ProjectContext`)
- Fields:
  - `String projectId`: required, regex `^[a-z0-9][a-z0-9_-]{0,63}$` (max length 64, lowercase ASCII alphanumeric, `_`, `-`)
  - `String env`: required, regex `^[a-z0-9][a-z0-9_-]{0,63}$` (max length 64)
- Constants:
  - `DEFAULT_PROJECT_ID = "default"`
  - `DEFAULT_ENV = "local"`
  - `WILDCARD = "*"` (allowed ONLY in rule/grant/config scope columns, NEVER as an active runtime `ProjectContext`)
  - `ProjectContext.DEFAULT = new ProjectContext("default", "local")`
- Validation rule: Constructor rejects `null`, blank, `"*"`, `".."`, slashes, uppercase, or length > 64 with `ProjectScopeViolationException(INVALID_PROJECT_SCOPE)`.

### `Profile` Additions (`com.qualityos.core.profile.Profile`)
- `AgentMode mode` (non-null, default `AgentMode.GENERAL`)
- `boolean allowMemoryInQa` (default `false`)
- Helper method: `boolean isQaMemoryRestricted()` -> `return mode == AgentMode.QA && !allowMemoryInQa;`

### `Principal` Additions (`com.qualityos.core.security.Principal`)
- `Set<String> allowedProjects` (unmodifiable; `Set.of("*")` in legacy single-node default when unconfigured)
- `Set<String> allowedEnvs` (unmodifiable; `Set.of("*")` in legacy single-node default when unconfigured)
- Helper: `boolean permitsProject(String projectId, String env)` -> checks exact match or `"*"` on BOTH sets (empty set -> `false`, fail-closed).

## 2. Database Schema — Dual-Track Flyway `V25__project_env_isolation.sql`

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V25__project_env_isolation.sql`)
```sql
-- V25: PRD-Q02 project_id and env isolation dimensions (SQLite)

ALTER TABLE sessions ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE sessions ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_sessions_project_env ON sessions (project_id, env, updated_at DESC);

ALTER TABLE runs ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE runs ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_runs_project_env ON runs (project_id, env, created_at DESC);

ALTER TABLE llm_calls ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE llm_calls ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_llm_calls_project_env ON llm_calls (project_id, env, created_at DESC);

ALTER TABLE tool_invocations ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE tool_invocations ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_tool_invocations_project_env ON tool_invocations (project_id, env, created_at DESC);

ALTER TABLE sandbox_whitelist ADD COLUMN project_id TEXT NOT NULL DEFAULT '*';
ALTER TABLE sandbox_whitelist ADD COLUMN env TEXT NOT NULL DEFAULT '*';
CREATE INDEX IF NOT EXISTS idx_sandbox_whitelist_project_env ON sandbox_whitelist (project_id, env, rule_type);

ALTER TABLE mcp_server_configs ADD COLUMN project_id TEXT NOT NULL DEFAULT '*';
ALTER TABLE mcp_server_configs ADD COLUMN env TEXT NOT NULL DEFAULT '*';
CREATE INDEX IF NOT EXISTS idx_mcp_server_configs_project_env ON mcp_server_configs (project_id, env);
```

> **Note to implementer**: Verify exact column names of `sessions`, `runs`, `llm_calls`, `tool_invocations`, `sandbox_whitelist`, and `mcp_server_configs` in existing migrations (`V1`–`V16`) before running tests — specifically check timestamp column names (`created_at` vs `started_at` vs `updated_at`) and `rule_type` vs `type` in `V5__sandbox_whitelist.sql` and adjust index column names accordingly so both SQLite and PostgreSQL migrations succeed cleanly!

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V25__project_env_isolation.sql`)
Identical `ALTER TABLE ... ADD COLUMN project_id VARCHAR(64) NOT NULL DEFAULT ...` and `env VARCHAR(64) NOT NULL DEFAULT ...` plus matching `CREATE INDEX IF NOT EXISTS` statements.

## 3. State & Propagation Rules

1. **Request Ingress**: `ProjectContextFilter` runs after `AuthenticationFilter` and before controllers; resolves `(projectId, env)` from headers `X-Project-Id` / `X-Env` (or defaults to `default`/`local` if `enforce-explicit=false`), validates format, checks `Principal.permitsProject`, opens `ProjectContextHolder.open(ctx)` (which sets MDC `projectId` and `env`), and closes in `finally`.
2. **Thread Handoff**: `RuntimeContextSnapshot.capture()` captures `ProjectContextHolder.current()`; `openInCurrentThread()` installs it and `Scope.close()` restores previous value.
3. **Persistence**: Every new `Session`, `RunRecord`, `LlmCall`, and `ToolInvocation` reads `ProjectContextHolder.current()` at creation time and persists `project_id` and `env`.

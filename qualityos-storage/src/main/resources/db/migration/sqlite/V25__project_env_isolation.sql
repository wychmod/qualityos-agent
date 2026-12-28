-- V25: PRD-Q02 项目与环境多空间隔离维度（SQLite 档）。
-- 严禁破坏既有数据：历史会话/运行/审计回填 default/local；沙箱白名单与 MCP 历史行回填 */*（全局基线/共享）。

ALTER TABLE sessions ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE sessions ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_sessions_project_env ON sessions (project_id, env, last_active_at DESC);

ALTER TABLE runs ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE runs ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_runs_project_env ON runs (project_id, env, accepted_at DESC);

ALTER TABLE llm_calls ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE llm_calls ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_llm_calls_project_env ON llm_calls (project_id, env, created_at DESC);

ALTER TABLE tool_invocations ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE tool_invocations ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_tool_invocations_project_env ON tool_invocations (project_id, env, created_at DESC);

ALTER TABLE sandbox_whitelist_entries ADD COLUMN project_id TEXT NOT NULL DEFAULT '*';
ALTER TABLE sandbox_whitelist_entries ADD COLUMN env TEXT NOT NULL DEFAULT '*';
DROP INDEX IF EXISTS ux_sandbox_whitelist_type_value;
CREATE UNIQUE INDEX IF NOT EXISTS ux_sandbox_whitelist_scope_type_value
    ON sandbox_whitelist_entries (project_id, env, type, value);
CREATE INDEX IF NOT EXISTS idx_sandbox_whitelist_project_env
    ON sandbox_whitelist_entries (project_id, env, type);

ALTER TABLE mcp_server_configs ADD COLUMN project_id TEXT NOT NULL DEFAULT '*';
ALTER TABLE mcp_server_configs ADD COLUMN env TEXT NOT NULL DEFAULT '*';
CREATE INDEX IF NOT EXISTS idx_mcp_server_configs_project_env
    ON mcp_server_configs (project_id, env);

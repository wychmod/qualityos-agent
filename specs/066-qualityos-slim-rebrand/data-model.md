# Data Model — Q01（Flyway V21 清理与留存模型）

## 1. 新增迁移：V21（SQLite / PostgreSQL 双轨）

**路径**：
- `qualityos-storage/src/main/resources/db/migration/sqlite/V21__drop_team_tasks_tables.sql`
- `qualityos-storage/src/main/resources/db/migration/postgresql/V21__drop_team_tasks_tables.sql`

**DDL 契约（双轨一致）**：

```sql
-- Q01: 移除与测开主平台冲突的团队任务看板表，保留 session_todos 单会话任务清单。
DROP TABLE IF EXISTS team_task_audit;
DROP TABLE IF EXISTS team_task_dependencies;
DROP TABLE IF EXISTS team_tasks;
```

## 2. 受影响表状态对照

| 表名 | 来源迁移 | Q01 状态 | 说明 |
| --- | --- | --- | --- |
| `team_tasks` | V13 | **DROPPED (V21)** | 团队任务主表移除 |
| `team_task_dependencies` | V13 | **DROPPED (V21)** | 团队任务 DAG 依赖表移除 |
| `team_task_audit` | V13 | **DROPPED (V21)** | 团队任务幂等审计表移除 |
| `session_todos` | V13 | **RETAINED** | 单会话计划进度清单完整保留 |
| `memory_entries` / `memory_candidates` | V4 / V15 | **RETAINED** | 供 SQLite 记忆与普通 Agent 模式保留（仅移除 Mem0 外部后端） |
| `scheduled_tasks` / `task_executions` | V6 | **RETAINED** | 供 v2 轻量定时接口保留（仅移除 v1 废弃 Controller） |
| `llm_calls` / `tool_invocations` / `sessions` / `runs` / `session_summaries` / `tool_result_refs` / `run_interactions` / `work_orders` / `file_change_records` / `task_workspaces` / `skill_packages` / `mcp_server_configs` / `hook_rules` / `hook_executions` / `preflight_runs` / `temporary_artifacts` / `sandbox_whitelist` / `notify_channels` | V1–V20 | **RETAINED (UNMODIFIED)** | 全部核心运行时与审计表结构零修改 |

## 3. 历史迁移不可变规则

- `V1__llm_calls.sql` 至 `V20__temporary_artifacts.sql`（SQLite 与 PostgreSQL 两套目录）内容 **100% 保持原样**，确保 Flyway 校验和与既有库升级路径完全兼容。

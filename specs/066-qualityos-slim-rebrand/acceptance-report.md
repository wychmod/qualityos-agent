# 验收报告 — QualityOS 仓库瘦身、去包袱与全线更名（Q01 / 066，基于上游 063 全量批次）

**Feature**: `066-qualityos-slim-rebrand`（PRD: [Q01-slim-and-rebrand.md](../../docs/requirements/qualityos/Q01-slim-and-rebrand.md)） · **版本**: `0.2.0` · **Flyway**: **V24**（`V24__drop_team_tasks_tables.sql`，SQLite / PostgreSQL 双轨） · **验收日期**: 2026-12-28

**分支**: `main`（基于最新 `origin/main@70b89c8` 含 041–063 全量 60 个上游提交，快进推送无强推）

---

## 1. 上游 60 个提交整合与裁剪决策

| 类别 | 模块 / 资产 | 处置结论 | 说明 |
| --- | --- | --- | --- |
| **完整纳入并更名 QualityOS** | `qualityos-knowledge`（063，V23 知识库） | **保留并更名** | 直接作为 Q08 测开知识库地基，含双路召回与 `KnowledgePage.vue` |
| **完整纳入并更名 QualityOS** | `qualityos-persona`（062 角色预设库） | **保留并更名** | 已内置 `qa-engineer`、`security-auditor`、`sre-troubleshooter`、`code-reviewer`、`general-assistant` 等模板，完美契合“测试 Agent 为主 + 普通 Agent 兼容”双模定位 |
| **完整纳入并更名 QualityOS** | `evals/`（059）与 041–061 运行底座 | **保留并更名** | 含 V21 工单续接、V22 断点续跑、Shell 实时输出与参数授权、成本估算、审批 diff 预览、单次结构化输出 |
| **按 Q01 坚决移除** | `website/`、`design/`、`examples/lesson31/`、`docs/sableos.md`、`docs/sable-labs.md`、`pages.yml` | **删除** | 独立官网 `qualityos-docs` 规划至 Phase 5 单独建仓 |
| **按 Q01 坚决移除** | Mem0 外部记忆后端、v1 废弃定时端点、`team_tasks` 团队看板（**V24** 双轨删表） | **删除** | 新增 `memory.backend=mem0` fail-fast 校验；保留 `session_todos`、v2 调度与 Markdown/SQLite 记忆 |

---

## 2. Harness 自动化验收矩阵（H2: TC-Q01-01 ~ TC-Q01-06）

| 用例 ID | 验证落点 | 关键断言 | 实跑结果 |
| --- | --- | --- | --- |
| **TC-Q01-01** | `MigrationV24DropTeamTasksTest`（`qualityos-storage`） | 真 SQLite + Flyway V1–V24：`team_tasks` / `team_task_dependencies` / `team_task_audit` 已移除；`session_todos`、`runs`、`llm_calls`、`tool_invocations`、`sessions`、`temporary_artifacts`、`run_checkpoints` 及 V23 知识库表完整可用 | 通过 |
| **TC-Q01-02** | `MemoryConfigurationTest` + `ScheduleApiControllerTest` + `ScheduledTaskE2ETest` | `memory.backend=mem0` / 未知值启动即抛 `IllegalArgumentException`（fail-fast）；`/api/v1/schedules` 返回 404；`/api/v2/schedules` 返回 200 | 通过 |
| **TC-Q01-03** | `SessionTodoApiControllerTest` + `JpaSessionTodoStoreTest` + `TodoToolsTest` | 移除 `team_tasks` 后单会话任务清单持久化与 API 全绿 | 通过 |
| **TC-Q01-04** | 全量 11 模块 `mvn -B clean verify` | 018–063 所有留存核心能力、`ArchitectureTest`（覆盖全部 11 模块）、`ToolSandboxWiringTest`、`ToolAttributesClassificationTest`、`ToolAuditArgumentMinimizerTest` 全绿 | 通过 |
| **TC-Q01-05** | `qualityos-boot-0.2.0.jar` 无 TTY 实跑 | 临时目录 `-Dqualityos.root=<tmp>` 执行 `init` + `run --agent smoke --message "hello qualityos" --output json`：V1–V24 自动建库，退出码 0，stdout 纯净 JSON（`status=COMPLETED`） | 通过 |
| **TC-Q01-06** | `npm ci && npm run build` + `AdminConsoleConfigurationTest` + `qos-agent serve` 实测 | `qualityos-admin-console@0.2.0` 2.23s 构建入库（含 `KnowledgePage` / `PersonasPage` / `HooksPage` / `OperationsPage`）；实启 Fat JAR 探测 `/api/v1/info` 返回 `app: "QualityOS", version: "0.2.0"`、`/admin/` 200 含 `QualityOS`、`/api/v2/schedules` 200、`/api/v1/schedules` 404 | 通过 |

---

## 3. 全量构建与测试实跑明细（H1 + H3）

环境：Windows，Oracle JDK `21.0.3`，Apache Maven `3.9.8`，Node `v24.18.0` / npm `11.16.0`。按各模块 `target/surefire-reports/TEST-*.xml` 与 `target/failsafe-reports/TEST-*.xml` 汇总（`mvn -B clean verify` 总耗时 `05:17`，**BUILD SUCCESS**）：

| 模块 | Surefire 实跑 | Failures | Errors | Skipped | 备注 |
| --- | --- | --- | --- | --- | --- |
| `qualityos-core` | 987 | 0 | 0 | 0 | 含 041–059 核心增强与审计最小化 |
| `qualityos-persona` | 98 | 0 | 0 | 0 | 含 12 预设角色模板（含 `qa-engineer` 等） |
| `qualityos-provider` | 70 | 0 | 0 | 0 | — |
| `qualityos-tool` | 417 | 0 | 0 | 0 | 含 Shell 实时输出与参数授权、沙箱守护测试 |
| `qualityos-storage` | 199 | 0 | 0 | 0 | 含 V21–V24 迁移及 `MigrationV24DropTeamTasksTest` |
| `qualityos-memory` | 73 | 0 | 0 | 0 | Markdown + SQLite 两档兼容 |
| `qualityos-channel-cli` | 57 | 0 | 0 | 0 | — |
| `qualityos-web` | 286 | 0 | 0 | 0 | 含 `AdminConsoleConfigurationTest` `TC-Q01-06` 与 v1 404 断言 |
| `qualityos-knowledge` | 28 | 0 | 0 | 0 | 063 本地知识库模块 |
| `qualityos-cli` | 98 | 0 | 0 | 0 | `qos-agent` CLI（含 `kb` / `persona` / `eval` / `run` / `serve`） |
| `qualityos-boot` | 121 | 0 | 0 | 2 | 本地无 PostgreSQL 跳过 2 项 PG IT |
| **Surefire 合计** | **2434** | **0** | **0** | **2** | — |
| **Failsafe 合计**（`qualityos-boot`） | **15** | **0** | **0** | **1** | 1 项 `KnowledgePostgresIT` 本地无 PG 跳过 |
| **总计** | **2449** | **0** | **0** | **3** | Spotless / Checkstyle / P3C / SpotBugs(0 bugs) / ArchUnit 全绿 |

- **H1 零残留扫描**：正则 `com\.sableos|sableos\.|sableos-|SABLEOS_` 在全部受控源码、配置、前端与 CI 中命中数 = **0**。
- **H4 红线核对**：V1–V23 历史迁移零改动；`qualityos-core` 零反向依赖；`.specify/memory/constitution.md` 依治理条款未由 AI 擅改。

# Feature Specification: QualityOS 仓库瘦身、去包袱与全线更名（Q01）

**Feature Branch**: `feat/qualityos-rebrand`

**Created**: 2026-12-28

**Status**: Accepted (2026-12-28)

**Input**: [Q01-slim-and-rebrand.md](../../docs/requirements/qualityos/Q01-slim-and-rebrand.md)

> **核心总结**：在不破坏现有运行时核心能力（018–040）的前提下，清理原课程演示资产、重型外部记忆依赖（Mem0）、废弃 v1 定时端点与团队任务看板（TeamTask），同时保留单会话任务清单（`session_todos`）、Vue 调试控制台与普通 Agent 兼容能力，将工程坐标、模块名、Java 包名、配置前缀、CLI 命令和控制台品牌全线统一为 **QualityOS（`qualityos-agent`）**，为后续测开内核演进（Q02–Q09）建立干净基线。

## User Scenarios & Testing *(mandatory)*

### User Story 1 - 清理历史演示包袱与冲突子系统 (Priority: P1)

作为 QualityOS 架构维护者，我希望先把与测开体系无关的原课程官网资产（`website/`、`design/`、`examples/lesson31/`、`docs/sableos.md`、`docs/sable-labs.md`、`.github/workflows/pages.yml`）以及冗余/冲突代码（Mem0 记忆后端、v1 废弃调度端点、`team_tasks` 团队看板）彻底清理干净，且不影响 `session_todos` 和既有核心运行时功能。

**Why this priority**: 先删除冗余代码再执行全局包名与坐标重构，能减少大量无意义的重命名与测试维护工作，并保证数据库迁移与 API 边界先收口。

**Independent Test**: 删除完成后，旧课程目录不再存在；配置 `memory.backend=mem0` 时启动期 fail-fast；请求 `/api/v1/schedules` 返回 404 而 `/api/v2/schedules` 正常返回 200；Flyway `V21` 成功删除 `team_tasks` 三表且 `session_todos` 读写与 `todo_write` / `read_todos` 全绿。

**Acceptance Scenarios**:

1. **Given** 仓库在干净的 `feat/qualityos-rebrand` 分支，**When** 完成冗余资产与代码清理并启动应用（SQLite + Flyway V1–V21），**Then** `team_tasks`、`team_task_dependencies`、`team_task_audit` 三张表已不存在，而 `session_todos`、`runs`、`llm_calls`、`tool_invocations`、`temporary_artifacts` 均完整可用。
2. **Given** 运维人员在配置中误填已下线的 `memory.backend=mem0`，**When** 启动 Spring Boot 应用，**Then** 启动期明确抛出非法后端异常并失败（fail-fast），不得静默回退到 Markdown 或 SQLite。
3. **Given** 客户端请求旧版 `/api/v1/schedules` 端点，**When** 发送 HTTP 请求，**Then** 返回 404；而请求 `/api/v2/schedules` 返回 200 五字段信封。
4. **Given** `team_tasks` 已删除，**When** Agent 调用 `todo_write` 与 `read_todos` 工具并查询 `GET /api/v1/sessions/{id}/todos`，**Then** 单会话任务清单读写与持久化恢复 100% 正常工作。

---

### User Story 2 - 全线更名为 QualityOS 坐标、包名、配置与 CLI (Priority: P1)

作为测开体系开发者，我希望将 Maven 聚合工程、全部 9 个模块目录与坐标、Java 包名（`com.sableos.*` → `com.qualityos.*`）、配置前缀与环境变量（`sableos.*` → `qualityos.*`、`SABLEOS_*` → `QUALITYOS_*`）、默认工作区（`.sableos` → `.qualityos`）与 CLI 命令（`qos-agent`）一次性统一为 QualityOS 规范，确保后续外部项目（`qualityos-hub`、`qualityos-api`、`qualityos-ui`）以统一品牌集成且代码库零旧名硬引用残留。

**Why this priority**: 命名统一是 Q02–Q09 所有新功能与新模块的共同地基，越早完成跨仓库耦合成本越低。

**Independent Test**: 除历史归档目录（`specs/001-*`~`041-*`、`docs/reports/`）外，全仓库源码/POM/YAML/前端/CI 中 `com.sableos`、`sableos.`、`SABLEOS_` 残留扫描命中数为 0；全量 `mvn -B clean verify` 通过；Fat JAR 无 TTY 执行 `qos-agent init` 与 `qos-agent run --output json` 退出码 0 且 stdout 为合法 JSON。

**Acceptance Scenarios**:

1. **Given** 全部 9 个 Maven 模块已更名为 `qualityos-*` 且 Java 包名已迁至 `com.qualityos.*`，**When** 运行 `mvn -B clean verify`，**Then** Spotless、阿里 P3C、Checkstyle、SpotBugs/FindSecBugs、ArchUnit（`ArchitectureTest`）与全部 Surefire/Failsafe 单元测试和集成测试零失败通过。
2. **Given** 构建出 `qualityos-boot` 可执行 Fat JAR，**When** 在空临时目录通过 `-Dqualityos.root=<tmp>` 执行 `qos-agent init` 与 `qos-agent run --agent <name> --input "..." --output json`（Mock Provider，无 TTY），**Then** 进程退出码为 0，stdout 为纯净可解析 JSON（含 `traceId`/`runId`），日志不污染 stdout。
3. **Given** 全仓库静态文本扫描（排除 `specs/001-*`~`041-*`、`docs/reports/`、`target/`、`node_modules/`、`static/admin/`、`.agents/`），**When** 搜索 `com.sableos`、`sableos.`、`SABLEOS_`，**Then** 匹配数为 0。

---

### User Story 3 - 保留并适配 Vue 调试控制台为 QualityOS 品牌 (Priority: P2)

作为测开与普通 Agent 使用者，我希望保留原有的 Vue 管理与调试控制台，完成 `QualityOS` 品牌文案/标题/配置适配并重新编译入库静态资源，从而既可以继续在浏览器里作为普通 Agent 对话调试，也能查看审计、诊断、沙箱白名单与上线前试跑。

**Why this priority**: 控制台是重要的本地调试和通用 Agent 入口，必须在后端改名后同步重建入库，避免页面报错或展示旧品牌名称。

**Independent Test**: 在 `qualityos-web/src/main/frontend/` 执行 `npm ci && npm run build` 零报错产出至 `qualityos-web/src/main/resources/static/admin/**`；启动 `qos-agent serve` 后访问 `/admin/` 返回 200 且 HTML 标题包含 `QualityOS`，调 `GET /api/v1/system/status` 返回标准五字段信封。

**Acceptance Scenarios**:

1. **Given** 前端源码已替换 `SableOS` 品牌文本与类型标识，**When** 执行 `npm ci && npm run build`，**Then** Vite 构建成功并将最新静态产物写入 `qualityos-web/src/main/resources/static/admin/**`。
2. **Given** `qos-agent serve` 正在运行，**When** 浏览器或测试客户端访问 `/admin/` 及 `GET /api/v1/system/status`，**Then** `/admin/` 返回 200 且页面标题为 `QualityOS`，API 返回 5 字段信封，审计、会话、工具、白名单、通知渠道、诊断页面均正常工作。

---

### User Story 4 - 工程文档、CI 与架构守卫基线同步 (Priority: P2)

作为仓库协作者与后续 Spec-Kit 流程执行者，我希望 `AGENTS.md`、`README.md`、`.github/workflows/ci.yml` 及 `ArchitectureTest` / `ToolSandboxWiringTest` 同步更新为 QualityOS 的新模块、新包名、新配置与实跑测试基线数，并明确记录本次不越权修改 `.specify/memory/constitution.md` 的治理边界。

**Why this priority**: `AGENTS.md` 是仓库内 AI coding agent 的唯一权威指南，若不与代码同步会导致后续 Q02–Q09 出现路径与命名漂移。

**Independent Test**: `ci.yml` 引用的路径和模块名与新工程 100% 吻合；`AGENTS.md` 与 `README.md` 中所有模块名、包名、CLI 命令与实跑测试数均有真实依据。

**Acceptance Scenarios**:

1. **Given** Q01 全部代码与前端变更完成，**When** 检查 `.github/workflows/ci.yml`、`AGENTS.md`、`README.md`，**Then** 不再引用已删除的 `pages.yml`、`website/`、`Mem0`、`TeamTask`、`LegacySchedule`，且记录的测试数与 `target/surefire-reports/TEST-*.xml` 实跑口径完全一致。

---

### Edge Cases

- **历史 Flyway 迁移校验和保护**：V1–V20 迁移 SQL 文件内容不得修改，否则既有库升级时报 Flyway checksum mismatch；所有删表只能通过新增 `V21__drop_team_tasks_tables.sql` 完成。
- **工作区外独立 worktree 防误删**：仓库内存在 `.agents/worktrees/*` 等外部 worktree 目录与 `docs/class copy/` 未跟踪目录，清理与全局替换脚本必须严格限定在当前工作区受控源码与指定删除目录内，严禁触碰 `.agents/` 或 `.git/`。
- **既有 SQLite 测试数据或旧配置前缀**：用户如在启动参数仍误传 `memory.backend=mem0`，必须 fail-fast 报错而非悄悄落到默认 Markdown 后端。
- **Windows 路径与编码安全**：全局重命名与目录移动在 Windows 下注意大小写敏感类重命名（如 `SableOsCli` → `QualityOsCli`、`SableOsApplication` → `QualityOsApplication`、`SableOsRuntime` → `QualityOsRuntime`）以及 UTF-8 无 BOM 编码保持。
- **宪章只读治理约束**：依据 `.specify/memory/constitution.md` 治理条款，AI agent 无权自行修改宪章原文，Q01 施工期间保持 `.specify/memory/constitution.md` 原样不动，由项目方按需另行审批修订。

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: 仓库 MUST 删除原课程与展示资产目录及文件：`website/`、`design/`、`examples/lesson31/`、`docs/sableos.md`、`docs/sable-labs.md`、`.github/workflows/pages.yml`。
- **FR-002**: 仓库 MUST 移除 Mem0 长期记忆后端实现与配置（`Mem0MemoryStore`、`Mem0Mode` 及对应测试/配置项）；当 `memory.backend` 显式配置为 `mem0` 或其他未支持值时，启动期 MUST fail-fast 失败，仅保留 `markdown` 与 `sqlite` 两种有效后端。
- **FR-003**: 仓库 MUST 移除已废弃的 v1 定时调度控制器 `LegacyScheduleApiController`（`/api/v1/schedules*` 返回 404），同时完整保留 v2 调度接口（`/api/v2/schedules*`）及其回归测试。
- **FR-004**: 仓库 MUST 移除团队任务看板子系统（`TeamTask*`、`TaskScope*`、`TaskAction`、`TaskConflictException`、`TaskDependencyException`、`TaskNotFoundException`、`TaskFingerprint`、`TaskMutationResult`、`TeamTaskTools`、`TeamTaskApiController` 及对应 DTO/JPA 实体/配置/测试），并 MUST 完整保留单会话任务清单（`SessionTodoItem`、`SessionTodoStore`、`JpaSessionTodoStore`、`SessionTodoEntity`、`SessionTodoRepository`、`TodoTools`、`SessionTodoApiController`、`SessionTodoPanel`）。
- **FR-005**: 持久化层 MUST 新增 SQLite 与 PostgreSQL 双轨 Flyway 迁移 `V21__drop_team_tasks_tables.sql`，幂等删除 `team_task_audit`、`team_task_dependencies`、`team_tasks` 三张表，且 MUST NOT 修改 V1–V20 任何历史迁移文件。
- **FR-006**: Maven 聚合工程与全部 9 个模块 MUST 更名为 `com.qualityos` / `qualityos-agent-parent` 与 `qualityos-{core,provider,memory,tool,channel-cli,web,storage,cli,boot}`，全部 Java 源码与测试包名 MUST 从 `com.sableos.*` 迁至 `com.qualityos.*`，核心入口类更名为 `QualityOsApplication`、`QualityOsCli`、`QualityOsRuntime`。
- **FR-007**: 配置属性前缀、系统属性与环境变量 MUST 统一为 `qualityos.*` / `QUALITYOS_*`（默认工作区根 `.qualityos`、默认 SQLite 文件 `qualityos.db`、CLI 命令名 `qos-agent`、MDC/Header/注释与元数据同步更名），且除历史归档外零 `com.sableos` / `sableos.` / `SABLEOS_` 残留。
- **FR-008**: Vue 调试控制台（`qualityos-web/src/main/frontend/`）MUST 保留全部调试、对话、审计、诊断、白名单、通知渠道、记忆查看功能，完成 `QualityOS` 品牌替换并通过 `npm ci && npm run build` 将静态产物更新入库至 `qualityos-web/src/main/resources/static/admin/**`。
- **FR-009**: 架构与质量守卫测试（`ArchitectureTest`、`ToolSandboxWiringTest`、`ToolAttributesClassificationTest`）MUST 全部更新至 `com.qualityos..` 并保持原有断言强度零削弱。
- **FR-010**: `AGENTS.md`、`README.md`、`.github/workflows/ci.yml` MUST 同步更新为 QualityOS 新结构、新命令与实跑测试基线。

### Key Entities *(include if feature involves data)*

- **Flyway Migration V21（双轨）**：仅执行 `DROP TABLE IF EXISTS team_task_audit; DROP TABLE IF EXISTS team_task_dependencies; DROP TABLE IF EXISTS team_tasks;`，保持 `session_todos` 及所有其他运行/审计表结构零改动。
- **Memory Backend Policy**：合法枚举收口为 `markdown`（默认）与 `sqlite`；未知值（含 `mem0`）在装配期抛出明确 `IllegalArgumentException` / 启动失败。

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001（零旧名残留）**：受控源码、POM、YAML、SQL（V21+）、前端源码与 CI 文件中 `com.sableos`、`sableos.`、`SABLEOS_` 匹配数为 **0**。
- **SC-002（全量质量门禁绿灯）**：`mvn -B clean verify` 全绿（Spotless、P3C、Checkstyle、SpotBugs/FindSecBugs、Surefire、Failsafe 全部 Failures = 0、Errors = 0）。
- **SC-003（精准裁剪验证）**：`TC-Q01-01` ~ `TC-Q01-06` 六组自动化验收用例全部实跑通过（V21 删表、`mem0` fail-fast、v1 调度 404 / v2 200、`session_todos` 存活、Fat JAR `qos-agent run --output json` 无 TTY 退出码 0、Vue 控制台 `/admin/` 返回 200 且含 `QualityOS`）。
- **SC-004（前端产物同步）**：`qualityos-web/src/main/frontend` 执行 `npm ci && npm run build` 成功，构建产物与仓库静态资源完全一致。
- **SC-005（零能力退化）**：所有保留的既有核心测试（018–023、025–040）除删去的 Mem0 / TeamTask / LegacySchedule 专属测试外全部 100% 保留并通过。

## Assumptions

- 本次改造在已切出的 `feat/qualityos-rebrand` 分支进行，不影响 `main` 分支保留的原 SableOS 历史记录。
- 独立官网与文档门户 `qualityos-docs` 已规划至 Phase 5 独立仓库建设，因此本仓直接删除原 `website/` 与 `design/` 无业务损失。
- `.specify/memory/constitution.md` 受宪章治理条款保护，AI 不自行修改；本特征所有设计严格遵守宪章全部核心原则（JDK 21、自实现 ReAct、禁用 Spring AI 自动 Tool 执行、显式 Provider 映射、单一 Tool 模块、审计落库、Sandbox 接口先行）。
- 本地环境无外部 PostgreSQL 实库时，`ArtifactRetentionPostgresIT` 按既有机制以 `assumeTrue` 跳过，PostgreSQL `V21` 迁移脚本通过静态语法与双轨一致性审查并在验收报告中如实登记。

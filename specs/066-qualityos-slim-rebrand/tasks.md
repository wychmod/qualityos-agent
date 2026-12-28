# Tasks: QualityOS 仓库瘦身、去包袱与全线更名（Q01）

**Input**: Design documents from `/specs/042-qualityos-slim-rebrand/`

**Prerequisites**: [plan.md](./plan.md), [spec.md](./spec.md), [research.md](./research.md), [data-model.md](./data-model.md), [contracts/rebrand-and-removals.md](./contracts/rebrand-and-removals.md), [quickstart.md](./quickstart.md)

**Organization**: Tasks are grouped by User Story (US1 → US2 → US3 → US4) so that US1 (slimming) compiles and passes independently BEFORE US2 (global package & module rebrand), minimizing blast radius and making rollback effortless.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies)
- **[Story]**: Which user story this task belongs to (`US1`, `US2`, `US3`, `US4`)

---

## Phase 1: Setup & Pre-Flight Baseline

**Purpose**: 确认干净分支状态并锁定删除/迁移边界，保护外部 worktree 与历史迁移。

- [x] T001 确认当前位于 `feat/qualityos-rebrand` 分支、历史 Flyway `V1`–`V20` 未被改动且记录待排除路径清单（`.agents/`、`specs/001-*`~`041-*`、`docs/reports/`、`docs/class copy/`、`.specify/memory/constitution.md`）

---

## Phase 2: User Story 1 - 清理历史演示包袱与冲突子系统 (Priority: P1) 🎯 瘦身独立里程碑

**Goal**: 先删除原课程展示资产、Mem0 适配器、LegacySchedule 控制器与 TeamTask 看板子系统，并新增双轨 Flyway `V21` 迁移；完整保留 `session_todos` 及全部 018–040 核心运行时。

**Independent Test**: US1 结束时（尚在原包名下）`mvn -B clean verify` 全绿；`QualityOsMigrationV21Test`、`MemoryConfigurationTest`（`mem0` fail-fast）、`ScheduleApiControllerTest`（v1 404 / v2 200）、`SessionTodoApiControllerTest` 全绿。

### 删除顶层历史资产

- [x] T002 [P] [US1] 删除顶层原课程与官网目录及文档：`website/`、`design/`、`examples/lesson31/`、`docs/sableos.md`、`docs/sable-labs.md`、`.github/workflows/pages.yml`

### 移除 Mem0 外部记忆后端并加 Fail-Fast 校验

- [x] T003 [P] [US1] 删除 Mem0 实现与测试文件：`sableos-memory/src/main/java/com/sableos/memory/store/Mem0MemoryStore.java`、`sableos-memory/src/main/java/com/sableos/memory/Mem0Mode.java`、`sableos-memory/src/test/java/com/sableos/memory/store/Mem0MemoryStoreTest.java`
- [x] T004 [US1] 更新 `sableos-boot/src/main/java/com/sableos/boot/MemoryConfiguration.java` 与 `sableos-boot/src/main/resources/application.yaml`：移除 `mem0MemoryStore` Bean 与 `memory.mem0.*` 配置，新增启动期校验使 `memory.backend=mem0` 或任意非 `markdown`/`sqlite` 值抛出 `IllegalArgumentException`（fail-fast）
- [x] T005 [US1] 更新记忆相关引用与测试：`sableos-core/src/main/java/com/sableos/core/memory/MemoryEntryRecord.java`、`sableos-memory/src/main/java/com/sableos/memory/LongTermMemoryStore.java`、`sableos-memory/src/main/java/com/sableos/memory/MemoryService.java`、`sableos-memory/src/main/java/com/sableos/memory/extraction/MemoryReconciliationProperties.java`、`sableos-memory/src/test/java/com/sableos/memory/store/ThreeBackendCompatibilityTest.java`（收敛为 `TwoBackendCompatibilityTest`）、`sableos-memory/src/test/java/com/sableos/memory/store/MemoryStoreContractTest.java`、`sableos-memory/src/test/java/com/sableos/memory/store/InMemoryMemoryStore.java` 及 `sableos-boot/src/test/java/com/sableos/boot/MemoryConfigurationTest.java`（新增 `TC-Q01-02` `mem0` fail-fast 断言）

### 移除 LegacySchedule（v1 废弃端点）

- [x] T006 [P] [US1] 删除 `sableos-web/src/main/java/com/sableos/web/api/LegacyScheduleApiController.java`，清理 `sableos-web/src/main/java/com/sableos/web/api/ScheduleApiController.java` 中对 v1 的冗余注释
- [x] T007 [US1] 更新 `sableos-web/src/test/java/com/sableos/web/api/ScheduleApiControllerTest.java` 与 `sableos-boot/src/test/java/com/sableos/boot/ScheduledTaskE2ETest.java`：移除旧 v1 兼容用例，补充 `TC-Q01-02` 断言 `/api/v1/schedules` 返回 404 且 `/api/v2/schedules` 返回 200

### 移除 TeamTask 团队看板（严格保留 `session_todos`）与新增双轨 V21

- [x] T008 [P] [US1] 新增双轨 Flyway 迁移 `sableos-storage/src/main/resources/db/migration/sqlite/V21__drop_team_tasks_tables.sql` 与 `sableos-storage/src/main/resources/db/migration/postgresql/V21__drop_team_tasks_tables.sql`（按外键逆序 `DROP TABLE IF EXISTS team_task_audit / team_task_dependencies / team_tasks`），确保 V1–V20 零改动
- [x] T009 [P] [US1] 删除 `sableos-core` 中 TeamTask 与 TaskScope 相关生产与测试类（保留 `SessionTodoItem.java` 与 `SessionTodoStore.java`）：`DefaultTaskScopeAuthorizer`、`DefaultTeamTaskServiceImpl`、`TaskAction`、`TaskConflictException`、`TaskDependencyException`、`TaskFingerprint`、`TaskMutationResult`、`TaskNotFoundException`、`TaskScopeAuthorizer`、`TaskScopeMembershipResolver`、`TaskScopeRole`、`TaskScopeType`、`TeamTask*` 及 `core/task/*Test.java` / `InMemoryTeamTaskStore.java`
- [x] T010 [P] [US1] 删除 `sableos-storage` 中 TeamTask JPA 实体/Repository/Store/测试（保留 `SessionTodoEntity`、`SessionTodoRepository`、`JpaSessionTodoStore`），并清理 `sableos-storage/src/test/java/com/sableos/storage/StorageTestApplication.java` 中已删类的引用
- [x] T011 [P] [US1] 删除 `sableos-tool` 中 `TeamTaskTools.java`、`TeamTaskToolsTest.java`，同步清理 `sableos-tool/src/test/java/com/sableos/tool/sandbox/ToolSandboxWiringTest.java` 中的 TeamTask 豁免项
- [x] T012 [P] [US1] 删除 `sableos-web` 中 `TeamTaskApiController.java`、`TeamTaskApiControllerTest.java` 及其 7 个 `TeamTask` DTO，清理 `sableos-web/src/main/java/com/sableos/web/GlobalExceptionHandler.java` 中已删 `Task*Exception` 处理器
- [x] T013 [US1] 删除 `sableos-boot/src/main/java/com/sableos/boot/task/TaskConfiguration.java`、`TaskScopeProperties.java`、`sableos-boot/src/test/java/com/sableos/boot/PersistentTeamTasksIntegrationTest.java`，清理 `sableos-cli/src/main/java/com/sableos/cli/SableOsRuntime.java`、`sableos-boot/src/main/java/com/sableos/boot/tool/ToolConfiguration.java`、`sableos-boot/src/test/java/com/sableos/boot/tool/ToolBeanScanStartupTest.java` 与 `sableos-boot/src/main/resources/application.yaml` 中的 TeamTask 装配（确认 `SessionTodoStore`、`TodoTools` 与 `SessionTodoApiController` 完整留存）
- [x] T014 [US1] 新增 `TC-Q01-01` 数据库迁移验收测试 `sableos-storage/src/test/java/com/sableos/storage/MigrationV21DropTeamTasksTest.java`（断言 V1–V21 执行后三张 team_task 表不存在，且 `session_todos` / `runs` / `llm_calls` / `tool_invocations` / `temporary_artifacts` 完整可读写），运行 `mvn -B spotless:apply` + `mvn -B clean verify` 验收 US1 全绿并打独立 git commit

**Checkpoint (US1)**: 瘦身完成且在旧坐标下全量门禁绿灯，安全进入全局更名。

---

## Phase 3: User Story 2 - 全线更名为 QualityOS 坐标、包名、配置与 CLI (Priority: P1)

**Goal**: 将 9 个 Maven 模块、Java 包名 `com.qualityos.*`、4 个核心 `Sable*` 类名、配置前缀 `qualityos.*`、15 个环境变量 `QUALITYOS_*`、默认工作区 `.qualityos` 与 CLI 命令 `qos-agent` 一次性迁移完成且零残留。

**Independent Test**: 零残留正则扫描命中数为 0；`mvn -B clean verify`（含 `ArchitectureTest` / `ToolSandboxWiringTest` / `ToolAttributesClassificationTest`）全绿；Fat JAR 无 TTY 执行 `qos-agent init` 与 `qos-agent run --output json` 通过（`TC-Q01-04`、`TC-Q01-05`）。

- [x] T015 [US2] 重命名 9 个模块目录（`sableos-*` → `qualityos-*`）并更新根 `pom.xml` 及 9 个子模块 `pom.xml` 的 `groupId`（`com.qualityos`）、`artifactId`（`qualityos-agent-parent` / `qualityos-*`）、`<name>` 与 `<description>`
- [x] T016 [US2] 迁移全部 9 个模块的 Java 源码与测试包目录（`src/{main,test}/java/com/sableos` → `src/{main,test}/java/com/qualityos`），并重命名核心类：`SableOsApplication` → `QualityOsApplication`、`SableOsCli` → `QualityOsCli`（`@Command(name = "qos-agent")`）、`SableOsRuntime` → `QualityOsRuntime`、`SableTool` → `QualityTool`、`SableToolContractTest` → `QualityToolContractTest`
- [x] T017 [US2] 全局更新受控代码与资源文件中的包声明、import、注释、配置前缀（`sableos.*` → `qualityos.*`）、系统属性与 15 个环境变量（`SABLEOS_*` → `QUALITYOS_*`）、默认工作区/库名（`.sableos` → `.qualityos`、`sableos.db` → `qualityos.db`、`spring.application.name=qualityos-agent`）、Markdown 记忆元信息标记（写路径 `<!-- qualityos:mem `）与架构守护测试（`ArchitectureTest`、`ToolSandboxWiringTest`、`ToolAttributesClassificationTest`）
- [x] T018 [US2] 更新 `config/dependency-check-suppressions.xml` 与 `.githooks/*`（`SKIP_SABLEOS_HOOKS` → `SKIP_QUALITYOS_HOOKS`）中的旧名引用
- [x] T019 [US2] 运行 `mvn -B spotless:apply` 与 `mvn -B clean verify`，修复任何编译、Checkstyle、P3C、SpotBugs 或测试断言问题直至 100% 全绿；执行 Fat JAR 无头 CLI 烟雾验收（`TC-Q01-05`）并打独立 git commit

**Checkpoint (US2)**: 后端 9 模块、CLI、全部架构测试与无头 Fat JAR 均以 `QualityOS` 命名全绿通过。

---

## Phase 4: User Story 3 - 保留并适配 Vue 调试控制台为 QualityOS 品牌 (Priority: P2)

**Goal**: 保留全部 Vue 调试与运维页面，将品牌文案/标题/包名更新为 QualityOS 并重新构建静态产物入库 `qualityos-web/src/main/resources/static/admin/**`。

**Independent Test**: `npm ci && npm run build` 零错误完成；`AdminConsoleConfigurationTest` 与启动 `/admin/` 验证通过（`TC-Q01-06`）。

- [x] T020 [US3] 更新 `qualityos-web/src/main/frontend/` 中 15 个含旧名的源文件（`index.html`、`package.json`、`src/components/AdminLayout.vue`、`src/i18n/index.ts`、`src/i18n/messages/en.ts`、`src/api/client.ts`、`src/api/endpoints.ts`、`src/router/index.ts`、`src/types/api.ts` 及对应页面文案），将品牌标识统一为 `QualityOS`
- [x] T021 [US3] 在 `qualityos-web/src/main/frontend/` 执行 `npm ci && npm run build`，核对产物写入 `qualityos-web/src/main/resources/static/admin/**` 并更新 `qualityos-web/src/test/java/com/qualityos/web/AdminConsoleConfigurationTest.java` 增加 `TC-Q01-06` 标题含 `QualityOS` 断言，跑通 `mvn -B clean verify` 并提交

**Checkpoint (US3)**: Vue 调试控制台已同步为 QualityOS 且入库产物与源码一致。

---

## Phase 5: User Story 4 & Polish - 文档、CI、零残留扫描与验收留证 (Priority: P2)

**Goal**: 同步仓库权威文档与 CI 流水线，执行全部 H1–H5 Harness 验收并出具 `acceptance-report.md`。

- [x] T022 [P] [US4] 更新 `.github/workflows/ci.yml`（模块路径、构建命令与环境变量对齐 `qualityos-*`）
- [x] T023 [P] [US4] 更新 `AGENTS.md` 与 `README.md`（同步 QualityOS 定位、新模块名、包名、CLI `qos-agent`、删除清单、宪章未擅动说明与新实跑测试基线数）
- [x] T024 [US4] 执行全套 H1–H4 Harness 终验：零残留正则扫描（命中数为 0）+ `mvn -B clean verify`（按 `TEST-*.xml` 汇总精确测试数）+ Fat JAR `qos-agent init` / `qos-agent run --output json` 无 TTY 实跑 + `qos-agent serve` 访问 `/admin/` 与 `/api/v1/system/status` 实测
- [x] T025 [US4] 输出 `specs/042-qualityos-slim-rebrand/acceptance-report.md`（记录提交哈希、H1–H4 证据、`TC-Q01-01..06` 实跑结果与 PostgreSQL 跳过登记），更新 `specs/042-qualityos-slim-rebrand/spec.md` 状态并在 `docs/requirements/qualityos/README.md` 勾选 Q01

---

## Dependencies & Execution Order

- **Phase 1 (T001)** → **Phase 2 / US1 (T002–T014)** → **Phase 3 / US2 (T015–T019)** → **Phase 4 / US3 (T020–T021)** → **Phase 5 / US4 (T022–T025)**
- US1 内部 `T002`、`T003`、`T006`、`T008`–`T012` 可高度并行；US4 内部 `T022`、`T023` 可并行。
- **关键防线**：US1 必须在 `T014` 验证 `mvn -B clean verify` 全绿并 commit 后，再进入 US2 的全局目录与包名重命名，确保变更边界清晰可回退。

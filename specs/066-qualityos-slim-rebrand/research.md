# Phase 0 Research & Decisions — Q01（QualityOS 瘦身与全线更名）

## D-01：先删冗余再做全局重命名（两段提交顺序）

- **Decision**: 先完成 US1（删除课程资产、Mem0、LegacySchedule、TeamTask + 新增 V21 迁移）并在原 `sableos-*` 坐标下跑通编译与针对性测试；再执行 US2（9 模块目录重命名、POM 坐标、Java 包迁移与标识符替换）和 US3（Vue 前端适配构建）。
- **Rationale**: 先把约 45 个将被删除的文件移出代码树，避免在包名迁移阶段把这些文件白白重命名一遍，且 US1 独立提交后一旦 US2 批量重命名出错，可直接回退到 US1 稳定绿灯节点。
- **Alternatives considered**: 删减与改名混在同一次提交里——排查编译错误时难以区分是删漏引用还是包名漏改，已否决。

## D-02：`memory.backend=mem0` 的下线策略（Fail-Fast）

- **Decision**: 删除 `Mem0MemoryStore`、`Mem0Mode`、`Mem0MemoryStoreTest` 及 `application.yaml` 中 `memory.mem0.*` 配置块；在 `MemoryConfiguration` 增加显式启动校验：当 `memory.backend` 不是 `markdown` 或 `sqlite`（含 `mem0`）时，直接抛出 `IllegalArgumentException("Unsupported memory.backend: ...")` 阻止应用启动。
- **Rationale**: 防止旧配置文件带着 `memory.backend=mem0` 升级后，因 `@ConditionalOnProperty(matchIfMissing = true)` 静默掉进默认后端或仅报晦涩的 `NoSuchBeanDefinitionException`，满足 PRD-Q01 的 fail-fast 约束（`TC-Q01-02`）。
- **Alternatives considered**: 只删除 `mem0MemoryStore` Bean 而不做显式参数校验——报错信息不直观且难以区分装配缺漏与非法配置，已否决。

## D-03：`TeamTask` 删除与 `SessionTodo` 精确解耦边界

- **Decision**: 在 `core/task`、`storage/task`、`tool/builtin`、`web/api`、`boot/task` 中按精确文件清单删除 `TeamTask*` 与 `TaskScope*` 相关类，**严格保留**以下 `SessionTodo` 闭环文件：
  - `core/task/SessionTodoItem.java`、`core/task/SessionTodoStore.java`
  - `storage/task/SessionTodoEntity.java`、`storage/task/SessionTodoRepository.java`、`storage/task/JpaSessionTodoStore.java`
  - `tool/builtin/TodoTools.java`、`TodoItem.java`、`TodoStore.java`、`InMemoryTodoStore.java`、`TodoStoreSessionAdapter.java`
  - `web/api/SessionTodoApiController.java` 及前端 `SessionTodoPanel.vue`
  - `cli/QualityOsRuntime.java` 中的 `SessionTodoStore` Bean 定义（仅删 `TeamTaskStore` Bean）。
- **Rationale**: `SessionTodo` 是单次 Agent 运行向用户/调试台暴露计划步骤的核心体验（036），与多角色团队看板（024 `team_tasks`）职责正交且独立可测。

## D-04：Flyway 历史迁移不可变原则与 V21 删表设计

- **Decision**: 严格保持 `V1`–`V20` SQL 文件字节级不动；在 `sqlite` 与 `postgresql` 双轨目录新增 `V21__drop_team_tasks_tables.sql`，按外键依赖逆序执行 `DROP TABLE IF EXISTS team_task_audit; DROP TABLE IF EXISTS team_task_dependencies; DROP TABLE IF EXISTS team_tasks;`。
- **Rationale**: 保护已有库升级时的 Flyway 校验和一致性，且 `DROP TABLE IF EXISTS` 保证全新库与升级库双向幂等。

## D-05：全量符号替换映射与边界防护

- **Decision**: 制定确定性替换矩阵并配合自动化脚本 + 人工复核：
  1. **受控替换范围**：9 个 Maven 模块目录、根 `pom.xml`、`config/`、`.githooks/`、`.github/workflows/ci.yml`、`AGENTS.md`、`README.md`。
  2. **严格排除范围**：`.git/`、`.agents/`、`.orca/`、`specs/001-*`~`041-*`、`docs/reports/`、`docs/class copy/`、`target/`、`node_modules/`、`.specify/memory/constitution.md`。
  3. **核心类与符号重命名**：
     - `SableOsApplication` → `QualityOsApplication`
     - `SableOsCli` → `QualityOsCli`（`@Command(name = "qos-agent")`）
     - `SableOsRuntime` → `QualityOsRuntime`
     - `SableTool` → `QualityTool`、`SableToolContractTest` → `QualityToolContractTest`
     - `com.sableos` → `com.qualityos`
     - `sableos.` → `qualityos.`、`sableos-` → `qualityos-`、`SABLEOS_` → `QUALITYOS_`
     - `.sableos` → `.qualityos`、`sableos.db` → `qualityos.db`、`<!-- sableos:mem ` → `<!-- qualityos:mem `（`MarkdownMemoryStore` 读路径同时兼容旧标记 `<!-- sableos:mem ` 以防历史 markdown 记忆损坏，写路径统一输出 `<!-- qualityos:mem `，并用常量避免残留正则误报）。
- **Rationale**: 兼顾“零旧名硬引用残留”与“Windows 下目录/文件名重命名安全（两步 `git mv` 防大小写碰撞）”。

## D-06：Vue 调试台品牌适配与产物入库

- **Decision**: 保留 `qualityos-web/src/main/frontend/` 全部 10+ 运维与对话页面，更新 `index.html`、`package.json`、`AdminLayout.vue`、i18n 中英文文案与 API/类型注释里的 `SableOS` → `QualityOS`，随后执行 `npm ci && npm run build` 刷新 `qualityos-web/src/main/resources/static/admin/**` 并一并纳入提交。
- **Rationale**: `mvn package` 不自动重建前端（`AGENTS.md` 硬约定），必须手工构建入库并经 `AdminConsoleConfigurationTest` + HTTP 烟雾测试验收。

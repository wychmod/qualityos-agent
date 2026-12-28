# PRD-Q01：仓库瘦身、去包袱与全线更名 `QualityOS`

> **本 PRD 是干什么的**：在不破坏现有运行时核心能力（018–040）的前提下，将当前 `SableOS` 仓库清理掉原课程演示资产、重型外部记忆依赖（Mem0）和与测开平台冲突的团队任务看板，统一更名为 **`QualityOS`**（Maven 坐标、Java 包名 `com.qualityos.*`、配置前缀 `qualityos.*`、CLI 命令 `qos-agent` 及 Vue 控制台品牌文案），同时**完整保留 Vue 调试台与普通 Agent 对话能力**，为后续所有测开内核改造建立干净、零历史包袱的编译与测试基线。

---

## 1. 背景与目标

- **目标定位**：本仓库转型为 QualityOS 测开全栈体系的核心智能体引擎 `qualityos-agent`，同时保留通过 API / CLI / Vue 控制台作为普通 Agent 调试与使用的能力。
- **为什么作为 Q01 首做**：后续 Q02–Q09 以及外部 `qualityos-hub`、`qualityos-api`、`qualityos-ui` 等项目都会强依赖本仓库的包名、API 契约、配置键和 CLI 命令；先一次性删冗余并完成更名，可以避免后续跨仓库大面积改名和死代码维护成本。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **删除原课程与官网演示资产**：
   - 删除 `website/`、`design/`、`examples/lesson31/`、`docs/sableos.md`、`docs/sable-labs.md` 及 `.github/workflows/pages.yml`（仅发布原官网的 workflow）。
2. **删除冗余外部记忆与冲突子系统**：
   - 删除 Mem0 适配器：`Mem0MemoryStore`、`Mem0Mode` 及对应配置/测试（保留 Markdown 与 SQLite 记忆供普通 Agent 使用）。
   - 删除废弃的 v1 定时接口：`LegacyScheduleApiController`（保留 v2 轻量调度接口）。
   - 删除团队看板子系统（024 的 `team_tasks`）：`TeamTaskApiController`、`TeamTaskTools`、`core.task.*` 及对应的 JPA Entity/Repository（**明确保留**单会话内进度清单 `session_todos`、`TodoTools`、`SessionTodoApiController` 与前端 `SessionTodoPanel`）。
3. **数据库冗余表清理（Flyway V21 双轨）**：
   - 新增 `V21__drop_team_tasks_tables.sql`（SQLite 与 PostgreSQL 双轨），清理 `team_task_audit`、`team_task_dependencies`、`team_tasks` 三张表（历史迁移 V1–V20 文件保持不可变，禁止修改历史 Flyway 校验和）。
4. **全线品牌与代码标识符重构为 `QualityOS`**：
   - 父 POM 与 9 个模块目录/artifactId：`sableos-*` → `qualityos-*`（`groupId: com.qualityos`、`artifactId: qualityos-agent-parent`）。
   - Java 顶层包名：`com.sableos.*` → `com.qualityos.*`（含 `ArchitectureTest` 规则与 `spring.factories` / AutoConfiguration / JPA `@EntityScan`）。
   - 核心配置前缀与环境变量：`sableos.*` → `qualityos.*`、`SABLEOS_*` → `QUALITYOS_*`；默认工作区目录 `.sableos` → `.qualityos`、默认库名 `qualityos.db`（提供启动期清晰报错提示，不保留隐式双前缀以免配置漂移）。
   - CLI 入口命令：`SableOsCli` → `QualityOsCli`，命令名 `qos-agent`（保留 `run` / `serve` / `chat` / `init` / `status` / `profile` / `provider` / `tool` / `session`）。
   - Vue 前端控制台（`qualityos-web/src/main/frontend/`）：**完整保留并适配**——移除已删的团队任务调用（如有），更新页面标题、Logo/Favicon、i18n 文案与 `README` 中的品牌名称为 `QualityOS`，并重新执行 `npm ci && npm run build` 将构建产物入库到 `static/admin/**`。
   - 更新顶层文档：`AGENTS.md`（同步新包名、新模块名、新基线测试数）、`README.md`、`ci.yml`。

### 2.2 本期明确不做（Out of Scope）

- 不改写现有 ReAct、MCP、Sandbox、FileChange（025）、Hook（029）、Preflight（030）、Recovery（032）、SingleRun（033）、Artifact（034）、Shell（039）的既有业务逻辑。
- 不升级 Spring Boot 3.5.16 → 4.x（仍按独立任务排期）。
- 不新增 Q02–Q09 的任何新功能代码。

---

## 3. 功能需求（FR）

- **FR-Q01-01（目录与死代码清零）**：仓库中不再存在 `website/`、`design/`、`examples/lesson31/`、`Mem0*`、`LegacyScheduleApiController`、`TeamTask*` 类与路由；删除项不可残留任何死配置、未引用的 DTO 或孤立测试。
- **FR-Q01-02（双轨迁移一致性）**：Flyway `V21__drop_team_tasks_tables.sql` 在 SQLite 与 PostgreSQL 均可幂等成功执行（`DROP TABLE IF EXISTS`），且历史 V1–V20 校验和 100% 不变。
- **FR-Q01-03（包名与配置零残留）**：除历史归档目录 `specs/001-*`~`041-*` 与 `docs/reports/` 外，全部源码（`src/main`、`src/test`）、`pom.xml`、`application.yaml`、前端 `src/`、CI 配置中无未替换的 `com.sableos` 或 `sableos.` 硬引用。
- **FR-Q01-04（Vue 调试台与 CLI 双入口无损可用）**：
  - `qos-agent serve` 启动后 `/admin/` 正常渲染 QualityOS 调试控制台，且可完成普通会话对话、审计查询、诊断与白名单查看；
  - `qos-agent run --agent <name> --input "..." --output json` 无 TTY 单次执行正常输出固定 JSON 字段与退出码 0；
  - `qos-agent chat` 交互模式仍可正常启动调试。
- **FR-Q01-05（架构测试同步生效）**：`ArchitectureTest`、`ToolSandboxWiringTest`、`ToolAttributesClassificationTest` 全部切换至 `com.qualityos..` 并通过校验，无降级、无删除断言。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态检查与命名零残留扫描

- [ ] `mvn -B spotless:check` 通过，零格式违规。
- [ ] `mvn -B clean verify` 通过（Spotless + 阿里 P3C + Checkstyle + SpotBugs/FindSecBugs 全绿）。
- [ ] 执行全仓库残留扫描脚本（排除 `specs/`、`docs/reports/`、`target/`、`node_modules/`），验证 `com.sableos`、`sableos-`、`SABLEOS_` 命中数为 **0**：
  ```powershell
  Select-String -Path (Get-ChildItem -Recurse -File -Include *.java,*.xml,*.yaml,*.yml,*.ts,*.vue | Where-Object { $_.FullName -notmatch '\\(target|node_modules|specs|static\\admin)\\' }) -Pattern 'com\.sableos|sableos\.|SABLEOS_'
  ```

### H2 · 自动化验收用例矩阵（TC-Q01-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q01-01** | 历史表清理与 Flyway 完整性 | 启动真 SQLite + Flyway V1–V21：`team_tasks` / `team_task_dependencies` / `team_task_audit` 不存在；`session_todos`、`runs`、`llm_calls`、`tool_invocations`、`temporary_artifacts` 全部完整存在且可读写 |
| **TC-Q01-02** | Mem0 与 LegacySchedule 下线断言 | 配置 `memory.backend=mem0` 时启动期 fail-fast 抛出明确非法后端异常（不再静默降级）；请求原 `/api/v1/schedules` 废弃端点返回 404，请求 `/api/v2/schedules` 返回 200 |
| **TC-Q01-03** | `session_todos` 独立存活回归 | 删除 `team_tasks` 后，`todo_write`、`read_todos` 工具及 `GET /api/v1/sessions/{id}/todos` 接口与持久化恢复测试全绿 |
| **TC-Q01-04** | 全量既有核心能力回归 | 018（SSE/Run）、019（预算/大结果）、020（原生工具往返）、021（并行工具）、022（审批与重启对账）、025（文件快照回退/Worktree）、028（Skill/MCP）、029（Hook）、030（Preflight）、032（故障恢复）、033（SingleRun）、034（Artifact）、039（Shell 结构化输出）既有全部单测与 IT 全绿 |
| **TC-Q01-05** | Fat JAR 无头 CLI 烟雾验收 | 使用构建出的 `qualityos-boot` Fat JAR 在临时目录（`-Dqualityos.root=<tmp>`）实跑 `qos-agent init` + `qos-agent run --output json`（Mock Provider）：退出码 0、stdout 为合法 JSON 且含 `traceId`/`runId`、零日志混入 stdout |
| **TC-Q01-06** | Vue 控制台构建与静态资源验收 | 在 `qualityos-web/src/main/frontend` 执行 `npm ci && npm run build` 成功；启动 `serve` 后请求 `/admin/` 返回 200、HTML 标题含 `QualityOS`、`GET /api/v1/system/status` 返回 5 字段信封 |

### H3 · 前端与集成命令实跑清单

```powershell
# 1. 前端重建并入库
cd qualityos-web/src/main/frontend; npm ci; npm run build

# 2. 全量构建与四层静态门禁 + Surefire + Failsafe
mvn -B clean verify

# 3. 核验 TEST-*.xml 汇总（记录实跑总数，Failures=0, Errors=0）
```

### H4 · 全局红线核对

- [ ] `qualityos-core` 零反向依赖（`ArchitectureTest` 实跑通过）。
- [ ] 全容器唯一 `TaskDecorator` 未被破坏，`RuntimeContextSnapshot` 跨线程传播测试全绿。
- [ ] `GlobalExceptionHandler` CRLF 字面量净化与 `TraceIds` 定点抑制完好保留。
- [ ] PostgreSQL 双轨 `V21` SQL 语法校验通过（有 PG 环境实跑，无 PG 环境明确登记在偏差栏）。

### H5 · 完成签收（全部勾选方可进入 Q02）

- [ ] H1–H4 全部通过，无新增跳过或降级断言。
- [ ] `AGENTS.md` 已更新为 QualityOS 新结构与新测试基线数。
- [ ] 已输出 `acceptance-report.md` 并在 `docs/requirements/qualityos/README.md` 勾选 Q01。

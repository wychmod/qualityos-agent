# 验收报告：PRD-Q07 确定性测开工作流（`072-deterministic-qa-workflow`）

- **验收日期**：2026-12-30
- **对应 PRD**：`docs/requirements/qualityos/Q07-deterministic-qa-workflow.md`
- **验收状态**：✅ 全量 `mvn -B clean verify` 全绿（Spotless / Checkstyle / 阿里 P3C / SpotBugs+FindSecBugs / ArchUnit 随反应器通过）
- **Flyway 迁移**：**V30**（`qa_workflows`，SQLite / PostgreSQL 双轨）。新增 `workflow_definitions` / `workflow_runs` / `workflow_node_executions`
- **分支**：`wychmod/feat-072-deterministic-qa-workflow`（从 `origin/main` 的 `e80968556027` 拉出，该提交是 Q08 `#60`）
- **基线**：`origin/main` `e80968556027`（Q08）为 **Surefire 2,617 + Failsafe 15 = 2,632**，skipped 4；本 Feature 净增 **19** 项，门禁落地后 **Surefire 2,636 + Failsafe 15 = 2,651**，skipped 仍是 4

> 计数口径：仓库根 `mvn -B clean verify` 于 **2026-12-30T04:43:37+08:00** 结束，`BUILD SUCCESS`，总耗时 05:45。测试数从 `qualityos-*/target/{surefire,failsafe}-reports/TEST-*.xml` 的 `tests` / `failures` / `errors` / `skipped` 属性汇总（389 个 XML，属性各自匹配，不依赖属性顺序）。

---

## 1. 门禁实跑结果

### 1.1 测试

命令（仓库根目录，先 `mvn -B spotless:apply`，再）：

```text
mvn -B clean verify
```

| 模块 | 报告 | tests | failures | errors | skipped |
| --- | --- | ---: | ---: | ---: | ---: |
| qualityos-core | surefire | 1026 | 0 | 0 | 0 |
| qualityos-tool | surefire | 425 | 0 | 0 | 1 |
| qualityos-web | surefire | 317 | 0 | 0 | 0 |
| qualityos-storage | surefire | 241 | 0 | 0 | 0 |
| qualityos-boot | surefire | 169 | 0 | 0 | 2 |
| qualityos-cli | surefire | 121 | 0 | 0 | 0 |
| qualityos-persona | surefire | 98 | 0 | 0 | 0 |
| qualityos-memory | surefire | 73 | 0 | 0 | 0 |
| qualityos-provider | surefire | 72 | 0 | 0 | 0 |
| qualityos-channel-cli | surefire | 57 | 0 | 0 | 0 |
| qualityos-knowledge | surefire | 35 | 0 | 0 | 0 |
| qualityos-workflow | surefire | 2 | 0 | 0 | 0 |
| **Surefire 合计** | | **2,636** | **0** | **0** | **3** |
| qualityos-boot | failsafe | 15 | 0 | 0 | 1 |
| **Failsafe 合计** | | **15** | **0** | **0** | **1** |
| **总计** | | **2,651** | **0** | **0** | **4** |

相对 Q08 的模块差：workflow **新模块 2**（`WorkflowGraphValidatorTest`）、storage **238 → 241**（+3，`MigrationV30WorkflowsTest`）、web **313 → 317**（+4，`WorkflowApiControllerTest`）、cli **116 → 121**（+5，`WorkflowCommandTest`）、boot surefire **164 → 169**（+2 `QaWorkflowEndToEndTest` + 3 `WorkflowResilienceAndBudgetTest`）。其余模块与 Q08 相同。Failsafe 仍是 15。

Skipped 4 的构成与 Q08 相同，本 Feature 没有新增跳过：

- boot surefire 2 + failsafe 1：既有 3 条 PostgreSQL `assumeTrue`（本地无 PG 实库）。
- tool surefire 1：`DockerSandboxBackendIT` 整类跳过（本地无 Docker 守护进程）。

### 1.2 静态与架构门禁

同一轮 `mvn -B clean verify` 内：

| 关卡 | 结果 |
| --- | --- |
| Spotless / Checkstyle / 阿里 P3C（PMD 6.55） | 反应器 13 个模块全部 SUCCESS。未加 PMD 抑制。PMD 日志里的 `aktStatus is NULL` 是既有噪声，模块检查仍通过 |
| SpotBugs（effort Max / threshold Low）+ Find Security Bugs | boot 日志原文：`BugInstance size is 0` / `Error size is 0`。`classes needed for analysis were missing` 仍是既有噪声 |
| ArchUnit | `com.qualityos.arch.ArchitectureTest` **4/4**，0 失败。`qualityos-core` 不 import `com.qualityos.workflow` |
| OWASP dependency-check | 本地默认跳过（`Skipping dependency-check`），与既有门禁口径一致 |

**本 Feature 新增的 SpotBugs 定点抑制**（均带 `justification` 与撤销条件）：

| 位置 | 规则 | 理由 |
| --- | --- | --- |
| `AgentNodeInvoker` 构造器 | `EI_EXPOSE_REP2` | 注入的 `AgentService` 与 `RunCoordinator` 是共享协作者，本类不返回它们。撤销条件：新增暴露这些字段的 getter |
| `RunCoordinatorChildCanceller` 构造器 | `EI_EXPOSE_REP2` | 注入的 `RunCoordinator` 是共享协作者，本类不返回它。撤销条件：新增暴露该字段的 getter |
| `WorkflowApiController` | `SPRING_ENDPOINT` / 构造器 `EI_EXPOSE_REP2` | 端点类按仓库既有口径抑制；构造器注入的协作者不向外返回 |

管理台：`qualityos-web/src/main/frontend` 已执行 `npm ci && npm run build`（`vue-tsc --noEmit && vite build`，exit 0）。`WorkflowsPage.vue` 只读，模板没有 `v-html`，导航图标 `play` 是既有 `IconName`。构建产物在 `qualityos-web/src/main/resources/static/admin/`。本轮没有浏览器点击验收。

---

## 2. Harness 用例落点（TC-Q07-01 ~ TC-Q07-06）

| 用例 | 验证目标 | 自动化测试落点 | 本轮结果 |
| --- | --- | --- | --- |
| **TC-Q07-01** | 隐式环、无界重试、悬空节点、未知 Agent、未知 Schema 在落库前拒绝；六份内置模板在 `checkAgentExists=false` 时通过且只安装一次 | `com.qualityos.workflow.WorkflowGraphValidatorTest` | ✅ PASS（`tests=2`） |
| **TC-Q07-02** | `PR-TestGen` 第一次校验失败后自愈，输出合法 `qa.quality_gate.v1`，确定性节点没有模型调用 | `com.qualityos.boot.workflow.QaWorkflowEndToEndTest#testGenHealsUntilGatePasses` | ✅ PASS |
| **TC-Q07-03** | `Auto-Heal` 在 `maxAttempts=2` 耗尽后按相反顺序把 worktree 文件回滚到自愈前的 SHA-256，终态 `FAILED` | `#autoHealRollsBackInReverse` | ✅ PASS（该类 `tests=2`） |
| **TC-Q07-04** | 三条并行分支带上项目和 trace，取消后子节点 `CANCELLED`、下游 `SKIPPED` | `WorkflowResilienceAndBudgetTest#parallelCancelSkipsDownstream` | ✅ PASS |
| **TC-Q07-05** | 节点 2 失败后续跑跳过已成功的节点 1（执行次数仍为 1），节点 2、3 变为 `SUCCEEDED` | `#resumeSkipsSucceededNode` | ✅ PASS |
| **TC-Q07-06** | 令牌上限 500，节点 1 记 450、节点 2 记 100 后熔断为 `BUDGET_EXCEEDED`（合计 550），节点 2 保持成功，节点 3 `SKIPPED` | `#budgetStopsAfterSecondNode` | ✅ PASS（该类 `tests=3`） |

`WorkflowApiControllerTest` 为 `tests=4`（跨项目 403、缺失 404、图校验与空文档 400、`CI-Failure-Triage` 返回 `code=0`）。`WorkflowCommandTest` 为 `tests=5`（注册 `workflow run`、JSON 退出 0、非法 vars 退出 2、未知工作流与校验失败退出 2、失败 / 预算 / 超时 / 取消退出码）。`MigrationV30WorkflowsTest` 为 `tests=3`。

### 逐条断言要点

- **TC-Q07-01**：普通边成环的消息含「环」。`retryEdges.maxAttempts` 必须在 1..5。悬空节点、未知 Agent、未知 Schema 在 `saveDefinition` 之前失败。内置 YAML 用 SnakeYAML `SafeConstructor` 与严格 `LoaderOptions`（别名 50、深度 64、5 MiB、拒绝重复键与递归键）。
- **TC-Q07-02 / 03**：手写引擎加 `MemoryWorkflowStore`，不启 Spring。`shell` 是脚本化的 `QualityTool`。自愈边是 retry，不是普通边。`maxAttempts=2` 允许两次进入，第三次耗尽且不再执行目标。耗尽时按 `rollbackWorkspaceOnExhaust` 决定是否逆序回滚。
- **TC-Q07-04**：异步 `start` 在调用线程捕获 `RuntimeContextSnapshot` 后再提交虚拟线程池。测试轮询到终态后才 `close()`，因为 `close()` 会取消尚未结束的异步任务。
- **TC-Q07-05**：续跑跳过集合只含每个节点最新一条 `SUCCEEDED`。列表按 `startedAt` 再按 `attempt` 升序，最新一条胜出。`FAILED` / `CANCELLED` / `BUDGET_EXCEEDED` / `TIMED_OUT` 可以续跑；`RUNNING` / `PENDING` 拒绝。
- **TC-Q07-06**：请求里的非空预算覆盖定义预算。节点成功之后再比较 `prompt + completion + cache`，达到上限即 `BUDGET_EXCEEDED`，当前节点保持 `SUCCEEDED`。生产 `AgentNodeInvoker` 只拿到 `AgentService.process` 的文本，令牌记 0；本用例用假调用器记令牌。

---

## 3. V30 双轨迁移

| 轨道 | 文件 | 验证 |
| --- | --- | --- |
| SQLite | `db/migration/sqlite/V30__qa_workflows.sql` | `MigrationV30WorkflowsTest#sqliteCreatesWorkflowTables`、`#projectNameVersionIsUnique`：三张表，唯一索引 `uk_workflow_definitions_project_name_ver`，以及 `idx_workflow_runs_project_env`、`idx_workflow_runs_trace`、`uk_workflow_nodes_run_node_attempt`。时间列是 `INTEGER` |
| PostgreSQL | `db/migration/postgresql/V30__qa_workflows.sql` | `#postgresqlInstantsAreTimestamptz`：6 个时刻列是 `TIMESTAMPTZ` 而不是 `BIGINT`。`duration_ms` 是 `BIGINT`（耗时，不是时刻） |

`resumeCount` 不新增列，写在 `vars_json` 的 `__qosResumeCount`。API 用 `WorkflowVars.userVars` 把它从响应里拿掉。`MigrationV30WorkflowsTest` 在全量 XML 中为 `tests=3`，`failures=0`，`errors=0`，`skipped=0`。

---

## 4. 关键实现与架构取舍

| 主题 | 决策 |
| --- | --- |
| **新模块** | `qualityos-workflow` 只依赖 core。根 `pom.xml` 的 `<modules>` 与 `<dependencyManagement>`、`qualityos-boot` 依赖、`ArchitectureTest` 的 `NON_CORE_MODULES` 与 `MODULE_PACKAGES` 已登记。web 与 cli 不依赖 workflow |
| **存储不解析 YAML** | `JpaWorkflowStore` 只存元数据与 `definition_yaml`，读回的定义节点为空。`WorkflowDocuments.hydrate` 在节点为空时再解析。`JpaWorkflowStore` 不能声明为 `final`：`@Transactional` 在 Boot 默认 CGLIB 下要生成子类 |
| **引擎** | `DefaultWorkflowEngine` 由 `WorkflowConfiguration` 的 `@Bean(destroyMethod = "close")` 创建，配置类 `@ConditionalOnBean(WorkflowStore.class)`。并行分支用方法内的 `Executors.newVirtualThreadPerTaskExecutor()` 与 `Semaphore`，经 `RuntimeContextSnapshot.wrapCallable` 传播上下文。不用 `StructuredTaskScope`，也不在虚拟线程上对数据库加 `synchronized` |
| **Agent 节点** | `AgentNodeInvoker` 在 `RunCoordinator.accept` 之前绑定子运行。取消走 `RunCoordinatorChildCanceller`，子运行尚未受理时只记调试日志。`sessionManager` 的 `@Bean` 声明类型是 `JpaSessionManager`：`toolResultRefStore` 按具体类注入，工厂方法在实例化之前只能被看成声明类型 |
| **条件与工具节点** | 条件表达式是自写递归下降（`== != > >= < <= in && \|\|`，路径 `$.a.b` / `$.a[0]`），不用 SpEL。工具节点执行前 `ProfileContext.replace(null)`，`finally` 恢复。失败可捕获时，只解析错误消息第一个换行后的 JSON 对象 |
| **六条内置流水线** | `PR-CaseGen`（零克隆，`read_diff` → `search_qa_knowledge` → 去重 → `qa-case-author` → `case.save_draft`）、`PR-TestGen`、`Auto-Heal`、`UI-Explore-Gen`、`CI-Failure-Triage`、`Release-Risk-Gate`。启动时 `checkAgentExists=false` |
| **REST** | `WorkflowApiController`：`/api/v1/workflows` 与 `/api/v1/workflow-runs`（含 cancel / resume）。先认证，再 `ProjectScopeRequestSupport.reconcile`，读运行时做对象级项目校验（跨项目 403） |
| **CLI** | `qos-agent workflow run <name> --vars --project --env --output json`。退出码：成功 0、失败与预算 1、输入错误 2、超时 124、取消 130。`--output` 必须精确等于 `json`。stdout 用 `WorkflowCliView`，不直接序列化带 `Instant` 的节点记录 |
| **回调** | `callbackUrl` 在保存运行之前校验。沙箱拒绝映射 403。终态入队失败只记日志，不把已成功的运行改成失败 |

---

## 5. 改动范围

### 新增

- `qualityos-workflow`：引擎、图校验、条件表达式、模板替换、六份内置 YAML、`MemoryWorkflowStore`、`BuiltinWorkflowCatalog`
- `qualityos-core`：`com.qualityos.core.workflow` 端口（定义、运行、节点、预算、存储、引擎、异常）
- `qualityos-storage`：双轨 `V30__qa_workflows.sql`、`JpaWorkflowStore`、`MigrationV30WorkflowsTest`
- `qualityos-boot`：`WorkflowConfiguration`、`AgentNodeInvoker`、`RunCoordinatorChildCanceller`，以及 TC-Q07-02～06
- `qualityos-web`：`WorkflowApiController`、`WorkflowsPage.vue`、`api/workflows.ts`、路由 `/workflows`、导航项
- `qualityos-cli`：`WorkflowCommand`、`WorkflowExitCode`、`WorkflowCommandTest`

### 修改（生产）

- 根 `pom.xml`、`qualityos-boot/pom.xml`、`ArchitectureTest`
- `ReactConfiguration.sessionManager` 的声明返回类型改为 `JpaSessionManager`
- `QualityOsCli` 注册 `WorkflowCommand`
- 管理台英文与中文文案，以及 `static/admin/` 构建产物

**未改**：`.specify/memory/constitution.md`、历史迁移 V1–V29、Q08 的知识库实现、根目录 `README.md`。`.specify/feature.json` 被忽略，不入库。

---

## 6. 与既有运行时的兼容

1. 没有工作流存储的局部上下文不会创建 `WorkflowEngine`。`AgentNodeInvoker` 仍要求容器里已经有 `AgentService` 与 `RunCoordinator` 的 Bean 定义。
2. 063 / Q08 的知识库工具保持原样。`PR-CaseGen` 只调用已有的 `search_qa_knowledge`，不改 V29。
3. CLI 生产路径通过 `QualityOsRuntime` 取 `WorkflowEngine`，测试桩不启动 Spring，因此单测不执行无参 `Run()` 的真实装配。
4. 既有 `JdbcKnowledgeChunkStore.likeKeyword` 的 `toLowerCase(Locale.ROOT)` 未改。本 Feature 的新代码没有调用它。

---

## 7. 遗留项与说明

1. **PostgreSQL 未做实库回放**。V30 的 PostgreSQL 文件只做脚本同构断言，与既有 PG IT 一样。上线前应在 CI 的 PostgreSQL service 上跑完整 `V1→V30`。
2. **本机 skipped 4 不是 Q07 用例**。它们仍是 3 条无 PG 实库的 `assumeTrue` 和 1 条无 Docker 守护进程的沙箱 IT。
3. **生产 Agent 节点的令牌计数是 0**。`AgentService.process` 只返回文本。预算熔断的令牌断言在假调用器上。
4. **管理台工作流页没有做浏览器点击验收**。验收依据是 `npm run build` 成功，以及页面源码没有 `v-html`。

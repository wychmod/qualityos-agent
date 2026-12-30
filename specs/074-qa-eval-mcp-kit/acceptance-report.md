# 验收报告：PRD-Q09 Agent 评测引擎与 MCP 契约（`074-qa-eval-mcp-kit`）

- **验收日期**：2026-12-30
- **对应 PRD**：`docs/requirements/qualityos/Q09-agent-eval-and-mcp-kit.md`
- **验收状态**：✅ 全量 `mvn -B clean verify` 全绿（Spotless / Checkstyle / 阿里 P3C / SpotBugs+FindSecBugs / ArchUnit 随反应器通过）
- **Flyway 迁移**：**V31**（`qa_eval_and_mcp_kit`，SQLite / PostgreSQL 双轨）。新增 `eval_datasets` / `eval_cases` / `eval_runs` / `eval_case_results`
- **分支**：`wychmod/feat-074-qa-eval-mcp-kit`（从 `origin/main` 的 `70da5b749c4f` 拉出，该提交是 Q07 `#61`）
- **基线**：`origin/main` `70da5b749c4f`（Q07）为 **Surefire 2,636 + Failsafe 15 = 2,651**，skipped 4；本 Feature 净增 **20** 项，门禁落地后 **Surefire 2,656 + Failsafe 15 = 2,671**，skipped 仍是 4

> 计数口径：仓库根 `mvn -B clean verify` 于 **2026-12-30T09:00:13+08:00** 结束，`BUILD SUCCESS`，总耗时 06:02。测试数从 `qualityos-*/target/{surefire,failsafe}-reports/TEST-*.xml` 的 `tests` / `failures` / `errors` / `skipped` 属性汇总（396 个 XML，属性各自匹配，不依赖属性顺序）。`qualityos-eval` 自身没有 `TEST-*.xml`：引擎单测落在 `qualityos-boot`，不要把缺行当成少计。

---

## 1. 门禁实跑结果

### 1.1 测试

命令（仓库根目录，先 `mvn -B spotless:apply`，再）：

```text
mvn -B clean verify
```

| 模块 | 报告 | tests | failures | errors | skipped |
| --- | --- | ---: | ---: | ---: | ---: |
| qualityos-core | surefire | 1027 | 0 | 0 | 0 |
| qualityos-tool | surefire | 427 | 0 | 0 | 1 |
| qualityos-web | surefire | 317 | 0 | 0 | 0 |
| qualityos-storage | surefire | 244 | 0 | 0 | 0 |
| qualityos-boot | surefire | 175 | 0 | 0 | 2 |
| qualityos-cli | surefire | 128 | 0 | 0 | 0 |
| qualityos-persona | surefire | 98 | 0 | 0 | 0 |
| qualityos-memory | surefire | 74 | 0 | 0 | 0 |
| qualityos-provider | surefire | 72 | 0 | 0 | 0 |
| qualityos-channel-cli | surefire | 57 | 0 | 0 | 0 |
| qualityos-knowledge | surefire | 35 | 0 | 0 | 0 |
| qualityos-workflow | surefire | 2 | 0 | 0 | 0 |
| **Surefire 合计** | | **2,656** | **0** | **0** | **3** |
| qualityos-boot | failsafe | 15 | 0 | 0 | 1 |
| **Failsafe 合计** | | **15** | **0** | **0** | **1** |
| **总计** | | **2,671** | **0** | **0** | **4** |

相对 Q07 的模块差：core **1026 → 1027**（+1，`QaSchemaCatalogTest` 纳入 `eval.judge_score.v1`）、tool **425 → 427**（+2，`McpContractHarnessTest`）、storage **241 → 244**（+3，`MigrationV31EvalFrameworkTest`）、cli **121 → 128**（+7，`EvalRunCommandTest` 4 + `McpCommandTest` 3）、boot surefire **169 → 175**（+6，`EvalRunnerAndIsolationTest` 2 + `EvalGateAndJudgeTest` 3 + `PlaywrightMcpBenchmarkTest` 1）、memory **73 → 74**（+1，`LlmMemoryExtractorTest` 的 EVAL 门闩）。web 仍是 317，workflow 仍是 2。knowledge / persona / provider / channel-cli 与 Q07 相同。Failsafe 仍是 15。`qualityos-eval` 没有独立 Surefire 桶。

Skipped 4 的构成与 Q07 相同，本 Feature 没有新增跳过：

- boot surefire 2 + failsafe 1：既有 3 条 PostgreSQL `assumeTrue`（本地无 PG 实库）。
- tool surefire 1：`DockerSandboxBackendIT` 整类跳过（本地无 Docker 守护进程）。

### 1.2 静态与架构门禁

同一轮 `mvn -B clean verify` 内，反应器 14 个模块全部 SUCCESS：

| 关卡 | 结果 |
| --- | --- |
| Spotless / Checkstyle / 阿里 P3C（PMD 6.55） | 未加新的 PMD 抑制，除 `QaEvalEngineImpl.executeAll` 上既有口径的 `@SuppressWarnings("PMD.ThreadPoolCreationRule")`（方法内创建虚拟线程池）。PMD 日志里的 `aktStatus is NULL` 是既有噪声，模块检查仍通过 |
| SpotBugs（effort Max / threshold Low）+ Find Security Bugs | boot 日志原文：`BugInstance size is 0`。`classes needed for analysis were missing` 仍是既有噪声 |
| ArchUnit | `com.qualityos.arch.ArchitectureTest` **4/4**，0 失败。`qualityos-core` 不 import `com.qualityos.eval`。业务模块 13、非 core 模块 12 |
| OWASP dependency-check | 本地默认跳过（`Skipping dependency-check`），与既有门禁口径一致 |

**本 Feature 新增的 SpotBugs 定点抑制**（均带中文 `justification` 与撤销条件）：

| 位置 | 规则 | 理由 |
| --- | --- | --- |
| `JpaEvalStore` 构造器 | `EI_EXPOSE_REP2` | 注入的仓库与 `ObjectMapper` 是共享协作者，本类不返回它们。撤销条件：新增暴露这些字段的 getter |
| `EvalApiController` | `SPRING_ENDPOINT` / 构造器 `EI_EXPOSE_REP2` | 端点类按仓库既有口径抑制；构造器注入的协作者不向外返回 |

记录上的列表在紧凑构造器里内联 `List.copyOf`（`EvalCase`、`EvalRunCliView`、`ImportDatasetBody`、`CaseBody`），没有再加 `EI_EXPOSE_REP` 抑制。

本 Feature 没有改 Vue。没有执行 `npm ci`。`TC-Q09-06` 是 classpath 夹具，不是浏览器点击。

---

## 2. Harness 用例落点（TC-Q09-01 ~ TC-Q09-06）

| 用例 | 验证目标 | 自动化测试落点 | 本轮结果 |
| --- | --- | --- | --- |
| **TC-Q09-01** | 5 条黄金用例的 schema、必调工具、禁调工具、令牌与时延和审计对齐，同一运行重打分一致 | `com.qualityos.boot.eval.EvalRunnerAndIsolationTest#fiveCasesReconcileAndRepeat` | ✅ PASS（该类 `tests=2`，0 失败 0 跳过） |
| **TC-Q09-02** | 基线对比：禁调工具、通过率下降超过 3%、平均令牌上升超过 30% 判 `GATE_FAILED`；CLI 退出码 4；跨项目 REST 403 | `EvalGateAndJudgeTest` | ✅ PASS（该类 `tests=3`） |
| **TC-Q09-03** | 合法 `eval.judge_score.v1` 记 `SCORED`；非法输出修一次仍失败则 `JUDGE_ERROR` 且分数为空 | 同上 `EvalGateAndJudgeTest` | ✅ PASS |
| **TC-Q09-04** | `RunMode.EVAL` 拒绝 `notify`、`write_file` 与未标注的变更工具，放行只读工具，外发钩子被压住 | `EvalRunnerAndIsolationTest` | ✅ PASS |
| **TC-Q09-05** | 合规 MCP 通过；坏名字、坏 schema、缺标注、错误码、图片 MIME、明文凭据都记违规 | `com.qualityos.tool.mcp.McpContractHarnessTest` | ✅ PASS（`tests=2`） |
| **TC-Q09-06** | Playwright 形态夹具发现工具、接受 `image/png`、读 `UI-Explore-Gen.yaml`、校验 `qa.test_cases.v1` | `PlaywrightMcpBenchmarkTest` | ✅ PASS（`tests=1`） |

同轮探针 XML（failures / errors / skipped 均为 0）：`ArchitectureTest` 4、`MigrationV31EvalFrameworkTest` 3、`EvalCommandTest` 9、`EvalRunCommandTest` 4、`McpCommandTest` 3、`HookSanitizationAndDedupTest` 10、`LlmMemoryExtractorTest` 9、`QaSchemaCatalogTest` 24。

### 逐条断言要点

- **TC-Q09-01**：手写引擎加内存存储，不启 Spring。通过用例的必调工具必须 `success()` 且 `executionMode` 为 `REAL`。令牌只加 `prompt + completion`，不加 cache。脚本化审计表是 `ConcurrentHashMap`，因为用例并发度为 2。第一次运行因禁调计数大于 0 而为 `GATE_FAILED`，两次分数相等。
- **TC-Q09-02**：退化用例的 `forbiddenTools` 含 `shell`，否则脚本化的 shell 调用不计入，门禁会误判 `GATE_PASSED`。CLI 用 `EvalCommand.Run` 桩，JSON 不含 `startedAt`。跨项目用独立 `MockMvc`，假引擎返回项目 `payment`，断言 `$.code` 为 403。
- **TC-Q09-03**：直接构造 `LlmJudgeEvalScorer`。合法 JSON 的 `overallScore` 为 0.8 时 `SCORED`。第一次非 JSON、第二次合法则修完后 `SCORED`。始终非 JSON 则 `JUDGE_ERROR` 且分数为 null。不编造成绩。
- **TC-Q09-04**：已打开的 `RunMode.EVAL` 上 `EvalRuns.isEval` 为真。`EvalToolGuard` 拒绝 `notify`、`write_file` 与未标注的 `ui.capture_screenshot`，原因含 `[DENIED:EVAL]`，放行 `READ_ONLY_SERIAL` 的 `read_file`。`DefaultLifecycleHookEngine.suppressesOutbound(EVAL)` 为真。记忆侧 `LlmMemoryExtractorTest` 断言 EVAL 返回 `SKIPPED_PREFLIGHT` 且没有插入候选。
- **TC-Q09-05**：工具名不合法时仍继续查 schema、标注、错误码和图片，不提前返回。`null` 工具只记名字违规。密钥样式的环境键（token / secret / password / credential / api_key / apikey）的值必须以 `env:` 或 `config:` 开头。CLI 映射在 `McpCommandTest`：缺参与非法参数为 2，连接失败为 3。
- **TC-Q09-06**：不启动浏览器。夹具发现类 Playwright 工具、接受 `image/png`、读取 classpath `/workflows/builtin/UI-Explore-Gen.yaml`（`name: UI-Explore-Gen`，工具 `browser.snapshot`，输出 `qa.test_cases.v1`），再用 `QaSchemaCatalog` 校验脚本化用例。Q04 这里只覆盖 `ImageContent` 规则，不是实盘截图管线。

---

## 3. V31 双轨迁移

| 轨道 | 文件 | 验证 |
| --- | --- | --- |
| SQLite | `db/migration/sqlite/V31__qa_eval_and_mcp_kit.sql` | `MigrationV31EvalFrameworkTest`：四张表，唯一索引 `uk_eval_datasets_project_name_ver`、`uk_eval_cases_dataset_key`，以及 `idx_eval_runs_dataset`、`idx_eval_case_results_run`。时间列是 `INTEGER` |
| PostgreSQL | `db/migration/postgresql/V31__qa_eval_and_mcp_kit.sql` | 时刻列断言：`created_at`、`started_at`、`finished_at` 共 3 个 `TIMESTAMPTZ`，脚本不含 `created_at BIGINT`。`duration_ms` 与 `max_latency_ms` 是 `BIGINT`（耗时，不是时刻） |

`MigrationV31EvalFrameworkTest` 在全量 XML 中为 `tests=3`，`failures=0`，`errors=0`，`skipped=0`。`WebSmokeIT` 日志显示已应用 31 个迁移，当前版本 `v31`。

---

## 4. 关键实现与架构取舍

| 主题 | 决策 |
| --- | --- |
| **新模块** | `qualityos-eval` 只通过 core 端口工作。根 `pom.xml` 的 `<modules>` 与 `<dependencyManagement>`、`qualityos-boot` 依赖、`ArchitectureTest` 的 `NON_CORE_MODULES` 与 `MODULE_PACKAGES` 已登记。web 与 cli 不依赖 eval。`pom.xml` 按任务声明依赖 `qualityos-workflow`，Java 源码不 import `com.qualityos.workflow`。父 POM 的依赖收敛是警告，ArchUnit 只看类依赖 |
| **与 059 并存** | `DefaultEvalRunner` / `EvalConfiguration` 保留。新引擎是 `QaEvalEngineImpl`，由 `QaEvalConfiguration` 在 `@Bean` 里 `new` 出来（类是 `final`，不是 `@Component`）。配置类 `@ConditionalOnBean(EvalDatasetStore.class)`。`EvalCommand` 的 `--suite` 改为非必填，缺套件时在 `call()` 里返回 059 的 `INPUT_ERROR`（3） |
| **退出码** | 059 的 `EvalExitCode` 0/1/2/3 不动。新子命令门禁失败是 `GATE_FAILED`（4）。契约草稿里「新命令 `INPUT_ERROR=2`」让位于 059：新命令的缺参、非法 `--output`、非法并发、缺套件、缺基线、`EvalNotFoundException` 与 `IllegalArgumentException` 都是 3。运行失败是 1。`TC-Q09-02` 断言退出码 4。MCP 校验是另一套：`McpVerifyExitCode` 通过 0、违规 1、参数错误 2、连接失败 3 |
| **隔离** | `RunMode` 增加 `EVAL`。`EvalRuns.isEval` 在模式为 EVAL 或入口为 `eval` 时为真。记忆提取与出站钩子走与 PREFLIGHT 相同的跳过。`EvalToolGuard` 拒绝非只读工具。`McpToolAdapter`：`readOnlyHint==TRUE` 且 `destructiveHint!=TRUE` 映射为 `READ_ONLY_SERIAL`，否则 `DEFAULT_UNKNOWN` |
| **评分** | 确定性分从审计读 schema、必调工具、禁调次数、令牌与时延。裁判 schema 名是 `eval.judge_score.v1`，已进入 `QaSchemaCatalog`。模型为 null 或量规为空白时记 `SKIPPED`，不记 `JUDGE_ERROR`。生产路径没有装配裁判客户端 |
| **门禁** | 通过率下降超过 0.03，或平均令牌上升超过 0.30，或 `forbiddenToolCount > 0`，即 `GATE_FAILED`。没有基线时禁调次数大于 0 也失败 |
| **引擎** | 用例并发用方法内的 `Executors.newVirtualThreadPerTaskExecutor()` 与 `Semaphore`，提交前捕获 `RuntimeContextSnapshot`。预算超出只停止继续收集尚未计分的结果，不取消已经提交的虚拟线程。不用 `StructuredTaskScope`，也不在虚拟线程上对数据库加 `synchronized` |
| **执行端口** | `EvalCaseExecutor` 在 core。boot 的 `SpringEvalCaseExecutor` 对非 WORKFLOW 调 `AgentService.process`，对 WORKFLOW 调 `WorkflowEngine.start`。用 `ObjectProvider`，缺 Bean 的局部测试不会在装配期炸开 |
| **存储** | `JpaEvalStore` 不能声明为 `final`：`@Transactional` 在 Boot 默认 CGLIB 下要生成子类。写方法带 `rollbackFor = Exception.class`。PostgreSQL 时刻列是 `TIMESTAMPTZ`。数据集没有 env 列，对象级校验用数据集的 `projectId` 加上活动 env |
| **REST** | `EvalApiController` 只依赖 core 的 `EvalEngine`。`POST/GET /api/v1/eval/datasets`、`POST /api/v1/eval/runs`、`GET /api/v1/eval/runs/{evalRunId}`。先认证，再对账作用域，读运行时做对象级项目校验。`EvalNotFoundException` 映射 404 |
| **CLI** | `qos-agent eval run` 与 `qos-agent mcp verify`。新子命令的 `--output` 必须精确等于 `json`。stdout 用 `EvalRunCliView`，不含 `Instant`。测试注入桩，不启动 Spring |

---

## 5. 改动范围

### 新增

- `qualityos-eval`：`DeterministicEvalScorer`、`LlmJudgeEvalScorer`、`BaselineRegressionGate`、`QaEvalEngineImpl`
- `qualityos-core`：`com.qualityos.core.eval` 的数据集、运行、评分与引擎端口，以及 `schemas/qa/eval.judge_score.v1.schema.json`
- `qualityos-storage`：双轨 `V31__qa_eval_and_mcp_kit.sql`、`JpaEvalStore`、`MigrationV31EvalFrameworkTest`
- `qualityos-boot`：`QaEvalConfiguration`、`SpringEvalCaseExecutor`，以及 TC-Q09-01～04 与 TC-Q09-06
- `qualityos-tool`：MCP 契约校验器与 `McpContractHarnessTest`
- `qualityos-web`：`EvalApiController`
- `qualityos-cli`：`McpCommand`、`EvalCommand.Run`、对应测试
- `docs/requirements/qualityos/MCP-CONTRACT.md` 与 `examples/mcp-templates/` 两份模板

### 修改（生产）

- 根 `pom.xml`、`qualityos-boot/pom.xml`、`ArchitectureTest`
- `RunMode`、`EvalRuns`、`EvalExitCode`、`EvalToolGuard`、`AgentService`、记忆提取、生命周期钩子、`QaSchemaCatalog`
- `McpToolAdapter.executionAttributes`、`McpClientService.listTools(String)`
- `QualityOsCli` 注册 `McpCommand`；`GlobalExceptionHandler` 映射 `EvalNotFoundException`

**未改**：`.specify/memory/constitution.md`、历史迁移 V1–V30、Q07 工作流与 Q08 知识库的行为、根目录 `README.md`、管理台 Vue。`.specify/feature.json` 被忽略，不入库。

---

## 6. 与既有运行时的兼容

1. 没有评测存储的局部上下文不会创建 `QaEvalEngineImpl`。059 的 `qos-agent eval --suite` 仍可用，缺 `--suite` 的退出码仍是 3。
2. Q07 的 `WorkflowEngine` 与 Q08 的 `search_qa_knowledge` 只被调用，不改 V29 / V30。`sessionManager()` 的声明类型没有动。
3. CLI 生产路径通过 `QualityOsRuntime` 取 core 的 `EvalEngine`。cli 的 `pom.xml` 不依赖 boot、workflow 或 eval。
4. web 只面向 `EvalEngine` 接口，不增加 web→eval 依赖。
5. 既有 `JdbcKnowledgeChunkStore.likeKeyword` 的 `toLowerCase(Locale.ROOT)` 未改。本 Feature 的新代码没有调用它，也没有新增 `toLowerCase(Locale.ROOT)`。

---

## 7. 遗留项与说明

1. **没有生产裁判客户端**。`JudgeModel` 取不到时裁判结果是 `SKIPPED`，不是失败。接上模型之前，门禁只看确定性分与基线。
2. **059 退出码优先于契约草稿**。新命令的输入错误是 3，不是契约里写的 2。环境类错误仍是 2。门禁失败是 4。不要把「2 = INPUT_ERROR」记成缺陷。
3. **MCP 退出码是 0 / 1 / 2 / 3**。通过、契约失败、参数错误、连接失败各占一个，与 eval 的 0–4 不是同一张表。
4. **TC-Q09-06 是夹具，不是浏览器**。没有实盘 Playwright，也没有点管理台。
5. **`qualityos-eval` 的 Maven 依赖包含 `qualityos-workflow`，类路径上不引用它**。这是任务清单要求的模块边，ArchUnit 不把它当成环。
6. **PostgreSQL 未做本机实库回放**。V31 的 PostgreSQL 文件只做脚本同构断言。上线前应在 CI 的 PostgreSQL service 上跑完整 `V1→V31`。
7. **本机 skipped 4 不是 Q09 用例**。它们仍是 3 条无 PG 实库的 `assumeTrue` 和 1 条无 Docker 守护进程的沙箱 IT。
8. **EVAL 复用 PREFLIGHT 的跳过文案**。记忆与钩子对外仍可能写 `SKIPPED_PREFLIGHT` / `PREFLIGHT`。行为是跳过写入与外发，文案没有单独改成 EVAL。
9. **重新导入数据集时，已有结果的外键会让替换回滚**。`saveDataset` 先按数据集删除用例再插入。

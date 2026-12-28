# 验收报告：PRD-Q02 双模式运行（`qa / general`）与项目/环境多空间隔离（`067-dual-mode-project-isolation`）

- **验收日期**：2026-12-28（含三路子代理对抗审查全部缺陷闭环复验）
- **对应 PRD**：`docs/requirements/qualityos/Q02-dual-mode-and-project-isolation.md`
- **验收状态**：✅ 已通过三路子代理对抗审查闭环复验并提交合入 `main`
- **Flyway 双轨迁移**：`sqlite/V25__project_env_isolation.sql`、`postgresql/V25__project_env_isolation.sql`
- **基线门禁实跑结果（`qualityos-*/target/**/TEST-*.xml` 口径）**：
  - **Surefire**：`2,449` 项（351 个 XML 报告），0 失败，0 错误，skipped 2（PG 实库 `assumeTrue`）
  - **Failsafe**：`15` 项（5 个 XML 报告），0 失败，0 错误，skipped 1（PG 实库 `assumeTrue`）
  - **合计**：**`2,464` 项测试，0 失败，0 错误**（较 Q01 基线 2,449 新增 15 项 Q02 自动化验收测试）
  - **静态与安全门禁**：Spotless、Checkstyle、PMD/P3C、SpotBugs + Find Security Bugs（0 bugs）、ArchUnit 全绿
  - **前端构建**：`qualityos-web/src/main/frontend` 执行 `npm ci && npm run build` 1.89s 全绿，零 `v-html`
  - **Fat JAR 离线回归**：`python examples/quickstart/verify.py qualityos-boot/target/qualityos-boot-0.2.0.jar` 全部 `PASS`（OpenAPI 87 条路径，CLI/Web/Memory/SQLite 审计对账通过）

---

## Harness H1–H5 验收核对矩阵

| 门禁 / 用例 | 验证目标 | 自动化测试 / 实证 | 结果 |
| --- | --- | --- | --- |
| **H1 · 静态、架构与日志白名单** | `mvn -B clean verify` 全绿；prod `LogstashEncoder` 白名单含 `projectId`/`env` 且真实 JSON 序列化输出并恢复两字段；唯一 `TaskDecorator` 无 `InheritableThreadLocal` | `ProjectMdcLogbackWhitelistTest.prodWhitelistAndLogstashEncoderEmitAndRestoreProjectAndEnv` + `ObservabilityConfigTest` + `ArchitectureTest` | ✅ PASS |
| **TC-Q02-01** | QA 模式零长期记忆召回、全部 3 个记忆工具（`save_memory`/`recall_memory`/`search_memory`）不可见且强行调用返回 `[DENIED:QA_MODE_MEMORY_DENIED]`、`MemoryTools` 纵深拒绝、终态候选提取与 `AgentService` 端到端零提取；`allow_memory_in_qa: true` 与 `GENERAL` 模式正常工作；非法枚举与非布尔值 fail-fast | `QaModeMemoryIsolationTest`（2 项，含 `AgentService` 端到端与 `allow_memory_in_qa`） | ✅ PASS |
| **TC-Q02-02** | 20 路并发虚拟线程交替 `(proj-a, fat)` 与 `(proj-b, uat)` 经真实 `ParallelToolDispatcher`、`JpaSessionManager`、`JpaRunStore`、`JpaLlmCallAuditor`、`JpaToolInvocationAuditor` 落库，四表 100% 零串味，跨项目列表/搜索/对象访问 403，粘性会话按项目分片 | `ProjectContextPropagationTest.twentyConcurrentVirtualThreadsPreserveProjectAcrossAllFourTablesAndQueries` | ✅ PASS |
| **TC-Q02-03** | 沙箱白名单按 `(projectId, env)` 硬隔离，真实 `HttpTools` 跨环境 `uat.order.local` 0 次外呼且落失败审计，未配置环境 `(payment, fat)` 默认 deny-all，`WhitelistFileReadAllowance` 同源隔离，`WhitelistCommand` 拒绝半通配死规则 | `ProjectScopedSandboxTest`（2 项） | ✅ PASS |
| **TC-Q02-04** | MCP 服务按 `(projectId, env)` 可见性隔离，`(payment, fat)` 工具在 `(order, fat)` 不可见、真实 `DiscoveryTools.discoverTools` 不命中、有/无 `ToolAuthorizationService` 均返回 `[DENIED:PROJECT_SCOPE_DENIED]`、`unregisterServerTools` 加锁 fail-closed、`McpConfigLoader` 解析 YAML `project_id`/`target_env` | `ProjectScopedMcpIsolationTest`（2 项） | ✅ PASS |
| **TC-Q02-05** | 真实业务与管理控制器（`SessionApiController`、`SandboxWhitelistController`、`ToolApiController`）经 `AuthenticationFilter` + `ProjectContextFilter` + `GlobalExceptionHandler` 验证：越权 403（零下游调用）、请求头与请求体冲突 400、跨项目对象读 403、空授权与 Gateway HMAC 强制模式 fail-closed、白名单匿名 401/非管理员 403/跨项目与写 `*/*` 403、`/api/v1/tools` 跨项目 MCP 过滤 | `ProjectAuthorizationGateTest.realControllersEnforceProjectAuthorizationAndIsolation` | ✅ PASS |
| **TC-Q02-06** | CLI `--project order --env fat` 在 `json`/`json2` 与 `--resume` 均正确透传输出；非法 `--project "../etc"`、`--env "PROD!"` 与 `enforce-explicit=true` 缺参在阶段 A 零启动精确以退出码 `2` 拒绝 | `RunCommandProjectScopeTest`（3 项） | ✅ PASS |
| **H3 · 双轨迁移与前端构建** | SQLite + PostgreSQL 双轨 `V25__project_env_isolation.sql` 覆盖 6 张表 + 6 个 `idx_*_project_env` 索引 + 作用域唯一索引；真实 V24→V25 存量行回填（`default/local` 与 `*/*`）及多项目同值查重不崩；Vue 顶栏支持 `qualityos.projectId`/`qualityos.env`、EN/ZH 双语与前端格式校验 | `MigrationV25ProjectIsolationTest`（3 项）+ `npm ci && npm run build` | ✅ PASS |
| **H4 · 运行时红线核对** | 零 `synchronized` 阻塞 I/O、零第二个 `TaskDecorator`、子委派/Preflight/Eval/记忆提取/交互恢复全链路传播 `ProjectContext`、`DefaultEvalRunner` 保留 `QA` 模式、日志 CRLF 字面量净化通过 FindSecBugs | SpotBugs 0 bugs + 全量测试 | ✅ PASS |

---

## 三路子代理对抗审查修复闭环清单

- **CRITICAL（5/5 已修复）**：
  1. 领域与存储查询/对象隔离：`Session`/`SessionListItem`/`RunRecord` 补齐 `projectId`/`env`；`DefaultAccessAuthorizer` 校验活动上下文与 `Principal.permitsProject`；`SessionRepository.findVisible`/`search` 下推 `project_id`/`env`；`JpaSessionManager` 非默认作用域粘性/控制台会话按 `(projectId, env)` 分片。
  2. `SandboxWhitelistController` 接入 `AccessAuthorizer.requireAdmin` 与 `ProjectScopeRequestSupport` 作用域读写鉴权（防匿名、非管理员与跨项目/全局接管）。
  3. 异步/子运行传播补齐：`DefaultDelegationServiceImpl`、`PreflightServiceImpl`、`DefaultEvalRunner` 改用 7 参 `RuntimeContextSnapshot`；`LlmMemoryExtractor.callWithTimeout` 虚拟线程包装 `RuntimeContextSnapshot`；`InteractionResumeSchedulerImpl` 恢复原运行作用域。
  4. `ToolRegistry`：`unregisterServerTools` / `markServerUnavailable` 统一加 `mcpSyncLock`、先删工具再删作用域，`isBlockedByProjectScope` 改为 fail-closed。
  5. `JpaSandboxWhitelistStore`：`findByTypeAndValue` 与 `seedIfNeeded` 改为按 `(project_id, env, type, value)` 精确查询，消除 V25 去唯一约束后的非唯一崩库风险。
- **HIGH & MEDIUM（全部修复）**：
  - `CreateSessionRequest` / `StartRunRequest` 与 `SessionApiController` / `RunApiController` 支持请求头与请求体冲突返回 `400`；`GET /api/v1/sessions` 在 `enforced` 下强制认证。
  - `McpServerAdminApiController` 补齐作用域过滤/写鉴权与目标作用域 URL 沙箱预检；`McpClientService` 启动期按目标 MCP 作用域校验远端 URL 并修复 `loadedToolNames`；`McpConfigLoader` 支持 YAML `project_id`/`target_env`。
  - `ToolApiController` 过滤不可用/跨项目 MCP 工具并在 `enforced` 下要求认证；`ToolExecutor` 在 `authorizationService == null` 时仍拦截跨项目 MCP 工具。
  - `WebAuthenticationResolver` 使 Gateway HMAC 与 mTLS 在 `enforce-explicit=true` 下遵循 fail-closed。
  - `DefaultEvalRunner.deriveProfile()` 与 `ProviderBackedSessionSummarizer.effectiveProfile()` 保留 `AgentMode.QA` 与 `allowMemoryInQa`；`MemoryTools` 增加 QA 纵深拦截。
  - `WhitelistCommand` 拒绝半通配死规则；`WhitelistFileReadAllowance` 统一委派 `WhitelistSandbox.enforce`；`DefaultSandboxWhitelistAdmin` 按 `(projectId, env, type)` 独立计量配额。
  - `RunCommand` 支持 `enforce-explicit` 阶段 A 退出码 2 校验与 `--resume` 作用域透传；`DefaultSingleRunService.executeResume` 继承并校验原运行作用域。
  - 前端 `client.ts` 对齐 `qualityos.projectId`/`qualityos.env` 契约并加标识校验，`zh.ts`/`en.ts` 补齐成对文案，`AdminLayout.vue` 阻止非法输入并重编 `static/admin/**`。
  - `ProjectScopeProperties` 启动期 fail-fast 校验默认标识；MDC 注释同步为 7 键。

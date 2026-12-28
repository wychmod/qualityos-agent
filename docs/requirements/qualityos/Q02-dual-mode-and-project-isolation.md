# PRD-Q02：`qa / general` 双模式运行与项目/环境多空间隔离

> **本 PRD 是干什么的**：在 `qualityos-agent` 内核中建立两道测开级隔离防线——一是 Agent 运行模式分离（**`qa` 测试质量模式**默认关闭隐式长期记忆写入与自动召回，保证测试可复现零污染；**`general` 通用助手模式**保留会话记忆兼容），二是**项目与环境多空间隔离（`ProjectContext(projectId, env)`）**，使同一套引擎可安全承接多个业务线和 `dev/fat/uat/prod-readonly` 多套测试环境，彻底杜绝测试 Agent 跨项目越权读数据或误打生产环境。

---

## 1. 背景与目标

- **测开痛点 1（隐式记忆污染）**：普通聊天助手会自动从对话中提取“长期记忆”并在下次对话注入上下文；但测试 Agent 要求**确定性、可复现**，如果上一次临时排障的结论被悄悄注入下一次回归，会导致用例结果飘忽不定（Flaky）。
- **测开痛点 2（多项目与多环境混用）**：当前引擎基于单工作区 `workspace.root`，缺乏 `projectId` 与 `env` 维度隔离；在真实测开体系中，订单项目与支付项目、FAT 环境与 UAT 环境的域名白名单、MCP 凭据、Skill 集合和审计数据必须严格隔离。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **Agent 双模式声明与执行门禁（`AgentMode`）**：
   - 在 `AGENT.md` frontmatter 与 `Profile` 模型中新增 `mode` 字段：`QA`（测试/质量保障模式）与 `GENERAL`（通用助手模式）；缺省向后兼容为 `GENERAL`，但所有新建测试模板默认 `QA`。
   - **`QA` 模式硬约束**：
     - 默认禁用 027 异步记忆候选自动提取（即使全局开关开启，对 `QA` 模式也硬排除）；
     - 默认禁用 `PromptBuilder` 中的隐式长期记忆召回（仅允许显式知识库 RAG 或 `AGENT.md` 静态规则注入）；
     - 默认自动排除 `save_memory` / `search_memory` 写记忆工具，防止 Agent 在测试过程中私自写入隐式状态；
     - 允许用户在 Profile 显式覆写 `allow_memory_in_qa: false`（默认恒为 `false`，审计记录该模式）。
   - **`GENERAL` 模式**：完整保留现有 Markdown / SQLite 记忆与普通对话体验。
2. **项目与环境上下文（`ProjectContext`）**：
   - 新增不可变值对象 `ProjectContext(String projectId, String env)`（校验白名单字符 `[a-z0-9_-]{1,64}`；未显式传参时默认 `default / local` 兼容单机调试，在 `enforced` 多项目模式下强制必传否则 400）。
   - 将 `ProjectContext` 正式纳入 `RuntimeContextSnapshot`（作为跨线程传播的第 7 份上下文，覆盖异步 Run、并行工具、子 Agent 委派、Hook 与审计日志 MDC 新增 `projectId` / `env` 两键，并同步写入 prod 档 `LogstashEncoder` 白名单）。
3. **按 `(projectId, env)` 隔离策略（Fail-Closed）**：
   - **Sandbox 白名单作用域扩展（Flyway V22）**：`sandbox_whitelist` 增加 `project_id` / `env` 列（默认 `*` 表示全局只读基线，项目级规则只能与全局基线求交集或在授权范围内收敛；**严禁 `env=uat` 命中 `env=fat` 的写规则**）。
   - **MCP 服务配置作用域**：`mcp_server_configs` 增加 `project_id` / `env` 维度，Agent 运行时仅可见匹配当前 `(projectId, env)` 或显式标注 `SHARED` 的 MCP 服务，凭据隔离。
   - **会话、运行与审计维度打标**：`sessions`、`runs`、`llm_calls`、`tool_invocations` 增加 `project_id`、`env` 列；查询接口（`/sessions/search`、`/audit`）按调用方身份被授权的 `allowedProjects` 过滤，跨项目查询一律 403/404（fail-closed）。
   - **CLI 与 API 透传**：HTTP Header `X-Project-Id` / `X-Env` 或请求体字段传入；`qos-agent run --project <p> --env <e>` 透传；Vue 控制台顶部增加轻量项目/环境切换器方便调试。

### 2.2 本期明确不做（Out of Scope）

- 不建设完整的企业 RBAC/SSO 用户中心（沿用 018 Bearer Token 配置，仅在 Token 配置上扩展 `allowedProjects` 与 `allowedEnvs` 白名单集合）。
- 不做跨物理机集群分片。

---

## 3. 功能需求（FR）

- **FR-Q02-01（双模式解析与校验）**：`AgentLoader` 解析 `AGENT.md` 的 `mode: qa | general`；非法枚举值在加载/诊断阶段 fail-fast 报错。
- **FR-Q02-02（QA 模式零隐式记忆污染）**：当 `Profile.mode == QA` 时，终态后不触发记忆提取、提示词组装零长期记忆召回、`save_memory` 工具不可见且若强行调用被 `ToolExecutor` 记 `DENIED`。
- **FR-Q02-03（上下文全链路跨线程传播）**：`ProjectContext` 在 HTTP 入站、虚拟线程异步 Run、只读并行工具批次（021）、子 Agent 委派（023）、异步 Hook（029）中 100% 透传并在 `finally` 恢复原线程状态，MDC JSON 日志稳定输出 `projectId` 与 `env`。
- **FR-Q02-04（沙箱与 MCP 环境硬隔离）**：某请求运行在 `(order, fat)` 时，仅命中 `(order, fat)` 及全局基线白名单，绝不命中 `(order, uat)` 或 `(payment, fat)` 的规则；若目标环境未配置任何允许规则，默认 deny-all。
- **FR-Q02-05（Token 项目级授权门禁）**：在 `security.mode=enforced` 下，若认证令牌未包含目标 `projectId` 或 `env`，在进入 `AgentService` 之前即返回 403（零模型调用、零工具执行）。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态、架构与日志白名单核对

- [ ] `mvn -B clean verify` 全绿；新增 MDC 键 `projectId`、`env` 已同步加入 `logback-spring.xml` prod 档 `includeMdcKeyName` 白名单（并有单测断言 JSON 日志输出含此两键）。
- [ ] `RuntimeContextSnapshot` 覆盖所有跨线程入口，无 `InheritableThreadLocal`、无第二个 `TaskDecorator`。

### H2 · 自动化验收用例矩阵（TC-Q02-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q02-01** | QA 模式零记忆提取与零召回 | 预置长期记忆条目并开启全局自动提取开关；分别以 `mode=qa` 和 `mode=general` 运行同一任务：`qa` 模式提示词不含长期记忆、终态 `memory_candidates` 增量 = 0、尝试调用 `save_memory` 返回 `[DENIED:...]`；`general` 模式正常召回并提取 |
| **TC-Q02-02** | 跨线程并行工具上下文不串味 | 并发启动 20 个虚拟线程分别承载 `(proj-A, fat)` 与 `(proj-B, uat)`，每条触发并行只读工具（021）；断言每条 `tool_invocations` 与 `llm_calls` 落库的 `project_id`/`env` 与发起请求 100% 一致，零串味 |
| **TC-Q02-03** | 沙箱按 `(projectId, env)` 硬隔离 | 为 `(order, fat)` 配置域名 `fat.order.local`，为 `(order, uat)` 配置 `uat.order.local`；在 `(order, fat)` 下调用 `http_get(uat.order.local)` 被 Sandbox 拒绝（零出站网络请求）；未配置环境默认 deny-all |
| **TC-Q02-04** | MCP 服务按项目环境可见性隔离 | 注册仅属 `(payment, fat)` 的 MCP 服务；以 `(order, fat)` 启动运行：工具列表与 `discover_tools` 均不可见该 MCP 工具，强调返回 `DENIED` |
| **TC-Q02-05** | 越权项目/环境请求前置阻断 | 令牌仅授权 `allowedProjects=[order], allowedEnvs=[fat]`；发起 `(payment, fat)` 与 `(order, uat)` 运行及审计查询均返回 403，且 `llm_calls` 计数增量为 0 |
| **TC-Q02-06** | CLI 与 Vue 控制台透传验证 | `qos-agent run --project order --env fat --output json` 落库与 JSON 输出带正确 `projectId`/`env`；非法字符 `--project "../etc"` 阶段 A 零 Spring 启动直接拒答退出码非 0 |

### H3 · 数据库双轨与前端验证

- [ ] SQLite 与 PostgreSQL 双轨 `V22__project_env_isolation.sql` 均通过迁移与索引验证（旧数据默认回填 `project_id='default', env='local'`，零破旧测试）。
- [ ] 前端重建 `npm ci && npm run build` 通过，控制台切换项目/环境时请求头正确携带 `X-Project-Id` / `X-Env`。

### H4 · 全局红线核对

- [ ] 未配置项目/环境白名单时严格 fail-closed，绝不回退为“允许全部”。
- [ ] `projectId` / `env` 进日志前经字面量 `replaceAll("[\r\n]", "_")` 净化，通过 FindSecBugs `CRLF_INJECTION_LOGS` 校验。

### H5 · 完成签收

- [ ] TC-Q02-01 ~ 06 全部落地自动化测试且实跑全绿。
- [ ] `mvn -B clean verify` 全绿，输出 `acceptance-report.md` 并更新总索引。

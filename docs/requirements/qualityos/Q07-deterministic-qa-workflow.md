# PRD-Q07：确定性测开工作流编排引擎（`qualityos-workflow`）

> **本 PRD 是干什么的**：新增独立 Maven 模块 **`qualityos-workflow`**，用**确定性 DAG / 状态机（StateGraph）**来编排多角色测开 Agent 和确定性验证脚本，解决“把整条测试流水线丢给单个 ReAct 循环导致步骤跳步、循环失控、结果不可控”的业界通病。同时内置 **6 条开箱即用的测开核心流水线模板**（`PR-CaseGen` 纯 MCP 零克隆功能用例生成、`PR-TestGen` 容器跑测自动化脚本生成、`UI-Explore-Gen`、`CI-Failure-Triage`、`Auto-Heal`、`Release-Risk-Gate`），打通从触发、知识检索、存量查重、规划、生成、确定性执行、失败自愈到门禁回报的完整工程闭环。

---

## 1. 背景与目标

- **为什么不能只靠 ReAct**：ReAct 适合**单节点内的局部探索与工具决策**，但测开主流程（例如：先分析 Git Diff → 检索 PRD/OpenAPI → 生成结构化计划 → 在隔离 Worktree 写代码 → 跑真实单测/Playwright → 失败则最多自愈 3 次 → 输出严格门禁 JSON）必须由**代码级确定性状态机**严格控制流转条件、重试上限与成本预算。
- **架构纪律**：新增模块 `qualityos-workflow` 依赖 `qualityos-core` 契约，不反向污染 `qualityos-core`；工作流与每个节点均复用同一个 `traceId`、项目上下文（Q02）、结构化输出（Q03）、异步 Webhook 回调（Q05）与容器沙箱（Q06）。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **声明式工作流模型与执行引擎（`qualityos-workflow`）**：
   - 支持 YAML / JSON / Java DSL 定义工作流 `WorkflowDefinition`（版本化、启动或注册期做**拓扑判环与可达性静态校验**，仅允许声明显式有界 `RetryLoopEdge(maxAttempts <= 5)`）。
   - 支持 **4 类核心节点**：
     - `AGENT_NODE`：调用指定测试 Agent Profile，支持绑定输入上下文映射与 Q03 `OutputSchema`；
     - `DETERMINISTIC_TOOL_NODE`：**零 LLM Token** 直接调用指定确定性工具/MCP/容器命令（如跑 `mvn test`、跑 `playwright test`、拉取 Git Diff、计算覆盖率）；
     - `CONDITION_GATE_NODE`：基于上一节点结构化 JSON 字段（如 `exitCode == 0` 或 `triage.category == "TEST_SCRIPT_DRIFT"`）做确定性路由分支；
     - `PARALLEL_BRANCH_NODE`：在有界虚拟线程上并行执行多个只读/隔离节点（如同时跑接口测试与安全扫描），汇聚后继续。
   - **全局预算与断点状态持久化（Flyway V30）**：
     - 新增表 `workflow_definitions`、`workflow_runs`、`workflow_node_executions`（PG 时间列使用 `TIMESTAMPTZ`）；
     - 每个节点完成后持久化结构化输入/输出快照、耗时、子 `runId` 与状态（`PENDING | RUNNING | SUCCEEDED | FAILED | SKIPPED | CANCELLED`）；
     - 支持**单次工作流级总超时 + 总 Token 预算**，任一超限立刻中止后续节点并走统一失败收口；
     - 支持从指定失败节点**断点续跑（Resume）**，跳过已成功的前置节点避免重复烧 Token。
2. **内置 6 条标准测开流水线模板（“看代码走 MCP、跑代码进容器”双轨分离）**：
   - `PR-CaseGen`（**纯 MCP 零本地 Clone，生成功能测试用例**）：`Coding/GitHub MCP 拉 MR Diff 与关联需求(Tool, git.*)` → `RAG 检索 PRD/OpenAPI/历史缺陷(Tool)` → `用例系统 MCP 查存量用例防重复(Tool, case.*)` → `Case Designer(Agent, qa.test_cases.v1)` → `用例系统 MCP 写待评审草稿或 Webhook 回传 Hub(Tool)`；
   - `PR-TestGen`（**自动化测试代码生成 + 容器跑测自愈**）：`Git Diff & 精准影响面(Tool)` → `RAG 检索 PRD/OpenAPI(Tool)` → `Planner(Agent, qa.test_plan.v1)` → `Generator(Agent, 临时 Worktree 写测)` → `容器沙箱跑测(Tool)` → 失败则进 `Auto-Heal(有界 <= 2 次)` → 输出 `qa.quality_gate.v1`（可选通过 `git.*` MCP 提 MR）；
   - `UI-Explore-Gen`：`访问目标页面抓无障碍树与截图(Playwright MCP)` → `UI Planner(Agent)` → `UI Generator(Agent 写 Playwright spec)` → `确定性执行验证(Tool)`；
   - `CI-Failure-Triage`：`拉取失败日志/Trace/截图(Tool, 含 GitHub Actions/CI MCP)` → `RAG 查历史缺陷(Tool)` → `Triage Agent(多模态 + qa.failure_triage.v1)` → 输出缺陷草稿与根因；
   - `Auto-Heal`：`定位失败用例与变更 Diff(Tool)` → `Healer Agent(Worktree 修补)` → `沙箱复跑验证(Tool, 最多 3 次)` → 失败自动回滚快照（025），成功产出补丁 Diff；
   - `Release-Risk-Gate`：并行汇合单测/接口/UI/安全/性能结果 → `Risk Analyst Agent(qa.quality_gate.v1)` → 输出 `PASS | WARN | BLOCK` 裁决。
   - **与 `qualityos-design`（原 `test-generator`）分角色资产协同扩展**：工作流 YAML/DSL 原生支持将 `qualityos-design` 的 Phase 0～5 分角色 Prompt（输入质量专家 / 需求分析师 / 代码契约专家 / 领域状态机建模师 / MBT 架构师 / 用例生成专家）与 `check_artifacts.py` 确定性门禁编排为按档位路由的用例生产流水线（如 `PRD-TestDesign`，结合 `CONDITION_GATE_NODE` 阻断缺口、Q03 `qa.test_cases.v1` 输出与 `/resume` 断点人工微调），供上层 `qualityos-hub` 用例生产系统直接消费，而不改动 `qualityos-design` 既有的 Skill 与 WorkBuddy 分发形态。
3. **API、CLI 与 Vue 调试台只读视图**：
   - `POST /api/v1/workflows/{name}/runs`（同步/异步 + Webhook 回调，经 `AccessAuthorizer` + `ProjectScopeRequestSupport` + `Sandbox.enforce` 校验）、`GET /api/v1/workflow-runs`（按当前作用域分页列出）、`GET /api/v1/workflow-runs/{workflowRunId}`（含逐节点执行明细与子 `runId` 链接，跨项目返回 403）、`POST /api/v1/workflow-runs/{id}/cancel`、`POST /api/v1/workflow-runs/{id}/resume`。
   - `qos-agent workflow run <name> --vars <json> --output json` 支持直接在 CI 跑整条测开流水线。
   - Vue 控制台新增轻量化只读页面/抽屉展示工作流节点状态与每步输入输出，便于测开调试流水线。

### 2.2 本期明确不做（Out of Scope）

- 不做拖拽式低代码可视化画布编辑器（YAML/DSL 版本化入 Git 更利于测开代码评审与复用）。
- 不做跨多节点分布式事务编排引擎（保持单控制面 + 外部容器执行器简洁架构）。

---

## 3. 功能需求（FR）

- **FR-Q07-01（图结构合法性 fail-fast）**：含非法隐式环、悬空节点引用、未配置上限的循环边或引用不存在 Agent/Schema 的工作流定义，注册期直接 400 拒绝。
- **FR-Q07-02（确定性节点零 Token 执行）**：`DETERMINISTIC_TOOL_NODE` 与 `CONDITION_GATE_NODE` 执行时 `llm_calls` 增量严格为 0。
- **FR-Q07-03（有界自愈 + 失败自动回滚）**：`Auto-Heal` 循环达到 `maxAttempts` 仍未让确定性测试变绿时，必须自动调用 025 回退机制还原工作区脏改动，并将工作流置为 `FAILED`（附带各次尝试诊断）。
- **FR-Q07-04（全链路统一追踪与成本汇总）**：工作流终态报告自动汇总下属所有 `AGENT_NODE` 的 `promptTokens` / `completionTokens` / `cacheReadTokens` 与总耗时，并共享同一 `traceId`。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态、架构与模块边界门禁

- [ ] `mvn -B clean verify` 全绿；`ArchitectureTest` 新增规则校验 `qualityos-core` 不依赖 `qualityos-workflow`，`qualityos-workflow` 只通过 core 端口编排。

### H2 · 自动化验收用例矩阵（TC-Q07-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q07-01** | 工作流静态校验（判环与非法引用） | 提交含隐式死循环边、无上限重试边、指向不存在节点、引用不存在内置 Schema 的 4 组定义：全部在注册/校验阶段被拒（HTTP 400），零落库、零运行 |
| **TC-Q07-02** | `PR-TestGen` 端到端闭环（含自愈转绿） | 用 Mock Provider + 真实临时 Git Worktree + 真实确定性检查工具模拟 MR：第 1 次生成测试脚本故意触发失败 → `CONDITION_GATE` 自动路由到 `Healer` 节点修补 → 第 2 次确定性执行通过 → 工作流 `SUCCEEDED`、最终输出严格通过 `qa.quality_gate.v1` 校验、且确定性节点 `llm_calls=0` |
| **TC-Q07-03** | 自愈超限强制终止与自动回滚 | Mock `Healer` 连续 3 次修补后测试均失败（`maxAttempts=2`）：循环严格在 2 次后终止、Worktree 自动回滚到修改前快照（校验文件内容 SHA-256 恢复原状）、工作流终态 `FAILED` |
| **TC-Q07-04** | 并行分支上下文传播与取消级联 | `PARALLEL_BRANCH_NODE` 并行跑 3 个节点（均带 `(projectId, env)` 与 `traceId`）：正常态 3 节点均拿到正确 `ProjectContext` 并汇总；运行中途调用 `/cancel` → 在途分支节点与底层子运行均转为 `CANCELLED`，后续节点 `SKIPPED` |
| **TC-Q07-05** | 断点续跑（Resume）跳过已成功节点 | 3 节点串行工作流：节点 1 成功、节点 2 注入失败 → 解除故障后调 `/resume`：断言节点 1 执行次数仍为 1（未重跑、未重复扣 Token），节点 2 与节点 3 依次成功、工作流收敛 `SUCCEEDED` |
| **TC-Q07-06** | 总 Token 预算超限硬熔断 + CI CLI | 为工作流设总 Token 上限 500：节点 1 消耗 450、节点 2 准备启动或执行超限时立刻熔断中止（`BUDGET_EXCEEDED`）；`qos-agent workflow run CI-Failure-Triage --output json` 无 TTY 跑通并输出合法 JSON |

### H3 · 双轨迁移与前端构建

- [ ] SQLite 与 PostgreSQL 双轨 `V30__qa_workflows.sql` 均通过回放与外键约束测试（PG 使用 `TIMESTAMPTZ`）。
- [ ] 前端重建 `npm ci && npm run build` 通过，调试台可正常渲染工作流运行明细。

### H4 · 全局红线核对

- [ ] 并行分支严格复用 `RuntimeContextSnapshot`（含 `ProjectContext`、`TraceContext`、`PrincipalContext`），无 `InheritableThreadLocal`。
- [ ] 工作流支持 Q05 异步 Webhook 回调，进入唯一终态后仅触发 1 次投递。

### H5 · 完成签收

- [ ] TC-Q07-01 ~ 06 全部自动化实跑全绿，输出 `acceptance-report.md` 并更新总索引。

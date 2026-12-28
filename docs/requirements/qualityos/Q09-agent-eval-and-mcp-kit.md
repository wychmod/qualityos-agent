# PRD-Q09：Agent 质量评测引擎（`qualityos-eval`）与测开 MCP 接入规范

> **本 PRD 是干什么的**：完成测开智能体工程的最后一环——**用测试的思维测试 AI Agent 本身（Test-for-AI）**，并定立整个 QualityOS 生态的 **MCP 工具接入标准**。一方面新增 **`qualityos-eval`** 模块，基于真实审计轨迹（`llm_calls` + `tool_invocations`）对黄金测试集自动跑分（覆盖确定性指标 + LLM-as-a-Judge 语义指标），在修改 Prompt、升级模型或改版 Skill 时提供自动化回归门禁；另一方面发布 **《QualityOS 测开 14 大能力域 MCP 接入契约》**（含核心 `case` 用例中台、`design` 测试设计、`git` 代码平台、`precision` 精准、`perf` 压测、`metrics` 度量 BI、`env` 环境治理等）与自动化契约检验器（MCP Contract Harness），并跑通 `@playwright/mcp` 与 GitHub 官方 / CODING 薄封装代码仓 MCP 的标杆接入验证。

---

## 1. 背景与目标

- **为什么必须有 `qualityos-eval`**：测开同学最清楚“没有回归测试不敢改代码”；同理，没有 Eval 评测集，改一行 `AGENT.md` Prompt、换一个大模型版本、调整一次 RAG 切分策略，你根本不知道用例生成质量是变好了还是悄悄退化了。
- **为什么必须有 MCP 接入规范与契约检验器**：未来你会陆续建设 10 大测开子项目（接口、UI、精准、造数、压测、混沌、安全、日志归因等），每个子项目都要暴露 MCP Server 接入 `qualityos-agent`；必须趁早定死一套统一规范并用自动化测试工具校验，否则后面接 10 个子项目就会出现 10 种报错格式、内存爆炸、读写权限错标的问题。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **Agent 质量评测引擎（`qualityos-eval` + Flyway V31）**：
   - **评测数据集管理（`eval_datasets` / `eval_cases`）**：支持按任务类型（`TEST_CASE_GEN | FAILURE_TRIAGE | AUTO_HEAL | RISK_GATE`）版本化管理黄金评测集（输入 Prompt/上下文、预期结构化字段/关键词、预期必须调用/禁止调用的工具列表、参考答案与 Rubric 评分细则）。
   - **批量回放执行器（`QaEvalEngineImpl`，不与 059 `com.qualityos.core.eval.DefaultEvalRunner` 撞名）**：
     - 并发受控（复用 `qualityos.eval.concurrency`）批量执行单个 Agent 或 Q07 工作流，全程打标 `RunMode.EVAL`（隔离正式业务数据、在 `AgentService`/`LlmMemoryExtractor`/`DefaultLifecycleHookEngine` 中与 `PREFLIGHT` 同口径零提取/零真实外发，并扩展 `EvalToolGuard` 按 `ToolExecutionAttributes` 拦截所有非只读 MCP 写工具）；
     - 完整收集每条样本的 `runId`、结构化输出、审计轨迹（`llm_calls` Token/耗时/重试次数、`tool_invocations` 工具序列与拒绝次数）。
   - **双层评分器（`EvalScorer` SPI）**：
     - **确定性评分器（必跑、零成本）**：JSON Schema 合法率、必填字段完整率、工具轨迹断言（必调工具是否调用、禁调工具调用次数是否为 0）、生成测试代码语法/执行通过率（挂钩容器沙箱）、单样本 Token 预算与延迟达标率；其中 `TEST_CASE_GEN` 任务的确定性检查（唯一用例计数、必填项完备性、安全 CWE 标注、不可执行项强制 `SKIP/TBD`）可直接复用 `qualityos-design`（原 `test-generator`）的 `check_artifacts.py` 规则；
     - **语义评分器（LLM-as-a-Judge，可选/指定裁判模型）**：按明确 Rubric 维度打分（场景覆盖度、边界值识别度、根因证据充分性、无幻觉度；用例生成场景可复用 `qualityos-design` 的 `quality_checklist.md` 权重维度），输出结构化分数与逐项扣分理由（复用 Q03 强约束输出）。
   - **基线对比与 CI 质量门禁**：
     - 落库 `eval_runs` 与 `eval_case_results`；支持将本次 `evalRun` 与历史基线 `baselineEvalRunId` 逐维度对比（如通过率下降 > 3% 或越权工具次数 > 0 或单样本平均 Token 暴涨 > 30% 时判 `GATE_FAILED`）；
     - 新增 CLI 命令 `qos-agent eval run --dataset <id> --baseline <runId> --output json`：门禁通过退出码 0，退化返回非零退出码，直接作为 `qualityos-agent` 自身及业务测试 Agent 上线前的 CI 卡点。
2. **QualityOS 测开 14 大能力域 MCP 接入契约与检验器（`McpContractHarness`）**：
   - 定义统一接入规范文档与自动化校验规则：
     - **命名空间规范**：`<domain>.<verb>_<noun>`，14 大标准域为 **`case`（用例中台：`case.search_cases`、`case.get_case`、`case.create_draft_cases`、`case.link_execution_result`）**、**`design`（测试设计：`design.parse_prd`、`design.verify_artifacts`）**、**`git`（GitHub 官方 MCP / CODING OpenAPI 薄封装：`git.get_mr_diff`、`git.get_file`、`git.get_linked_issue`、`git.create_mr`）**、`ui`（`ui.take_screenshot`）、`api`（`api.execute_suite`）、`data`（`data.seed_order`）、`precision`（`precision.analyze_diff_impact`、`precision.find_uncovered_changes`）、`perf`（`perf.run_k6`、`perf.query_bottleneck`）、`chaos`（`chaos.inject_fault`）、`sec`（`sec.scan_endpoint`）、`obs`（`obs.query_trace`）、**`metrics`（质量与 AI 效能度量：`metrics.query_quality_kpi`、`metrics.get_flaky_topn`、`metrics.get_ai_roi`）**、**`env`（环境治理：`env.check_health`）**、`report`；
     - **读写属性声明**：每个 MCP Tool 必须显式标注 `readOnlyHint` / `destructiveHint` / `idempotentHint`，未标注一律按保守写工具串行处理且纳入审批候选；
     - **结构化错误码规范**：禁止裸抛大段堆栈，须返回可机读错误类别（`INVALID_PARAM | AUTH_DENIED | ENV_UNAVAILABLE | TARGET_TIMEOUT | BUSINESS_ASSERTION_FAILED`）；
     - **大载荷与多模态约束**：超大日志/Diff/报告须返回分页游标、截断保护或文件引用，图片须返回合规 `ImageContent(image/png|jpeg|webp)` 供 Q04 接入；
     - **安全前置**：远端 MCP 必须走 HTTPS/内网受控通道、凭据仅通过 `env:` / `config:` 引用（遵循 028），禁止裸密钥明文入库。
   - 提供 CLI 契约自检工具：`qos-agent mcp verify --server <name>` —— 自动连接指定 MCP Server，遍历其暴露的全部 Tool，校验 Schema 合法性、命名规范、读写标注、健康探测与脱敏合规，输出 Pass/Fail 报告。
3. **标杆 MCP 联调接入（首批样板）**：
   - 提供可运行的标准配置模板与集成夹具，验证与 **`@playwright/mcp`（UI 域）**、**GitHub 官方 MCP（只读 `repos,pull_requests,actions` 模式）/ CODING 薄封装 `git.*` MCP** 以及 **用例系统 `case.*` 契约桩** 的无缝联通。

### 2.2 本期明确不做（Out of Scope）

- 不在本仓库内直接实现全部测开子项目的业务后端（它们分别作为独立项目 `qualityos-hub` / `qualityos-api` / `qualityos-ui` / `qualityos-data` 等演进，通过本规范接入）。
- 不做复杂人工标注众包平台（评测集采用 Git 管理的 YAML/JSONL 文件导入为主，便于版本回溯与评审）。

---

## 3. 功能需求（FR）

- **FR-Q09-01（Eval 安全隔离）**：`RunMode.EVAL` 绝不污染生产/测试业务数据、绝不向正式通知渠道发消息、绝不触发隐式记忆写入。
- **FR-Q09-02（评分可复现与审计同源）**：确定性评分直接基于数据库 `llm_calls` / `tool_invocations` / `structuredOutput` 计算，同一轨迹重复评分结果 100% 确定一致。
- **FR-Q09-03（退化即阻断）**：当评测集出现关键指标退化（如 JSON 合法率跌破阈值、工具越权 > 0、语义平均分相对基线跌超容忍度）时，门禁返回 `GATE_FAILED` 且 CLI 退出码非 0。
- **FR-Q09-04（MCP 契约自动化把关）**：任何新接入的测开子项目 MCP Server 必须通过 `qos-agent mcp verify` 契约校验（零缺 Schema、零违规命名、零明文凭据），才能进入生产可用列表。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态、架构与模块边界门禁

- [ ] `mvn -B clean verify` 全绿；`ArchitectureTest` 确认 `qualityos-eval` 仅依赖既有 core 契约，不破坏单向依赖拓扑。

### H2 · 自动化验收用例矩阵（TC-Q09-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q09-01** | 黄金评测集导入与确定性评分对账 | 导入含 5 条样本的评测集（覆盖用例生成与失败归因），使用 Mock Provider 跑完 `EvalRunner`：断言每条样本 `RunMode=EVAL`、JSON 合规率 / 必调工具命中率 / 禁调工具零违规 / Token 与延迟统计均与 `llm_calls` & `tool_invocations` 实库记录精确相等 |
| **TC-Q09-02** | 基线对比与退化门禁阻断 | 先跑通一轮基线（得分 1.0，门禁 `GATE_PASSED`）；随后切换一个故意漏字段或越权调工具的劣质配置重跑并指定 `--baseline`：断言识别出退化维度、状态 `GATE_FAILED`、CLI `qos-agent eval run` 返回非零退出码 |
| **TC-Q09-03** | LLM-as-a-Judge 结构化裁判评分 | 配置 Mock 裁判模型按 Rubric 返回符合 `eval.judge_score.v1` Schema 的多维分数与理由：断言总分按权重准确加权落库；裁判返回非法格式时触发 Q03 自纠或明确记 `JUDGE_ERROR` 而不伪造高分 |
| **TC-Q09-04** | `RunMode.EVAL` 外发与副作用硬隔离 | 评测样本故意诱导 Agent 调用 `notify` 或写类工具：断言正式渠道收到次数 = 0、写类操作按 Eval 策略拦截/隔离、记忆候选增量 = 0 |
| **TC-Q09-05** | `McpContractHarness`（`mcp verify`）正负校验 | 启动两个本地测试 MCP Server：① 合规样例（规范命名、完整 JSON Schema、标注 `readOnlyHint`、返回合规 `ImageContent`）→ `mcp verify` 退出码 0；② 违规样例（缺 Schema、非法工具名、明文泄露 key）→ 精准报出违规清单且退出码非 0 |
| **TC-Q09-06** | 标杆 UI MCP（`@playwright/mcp` 协议兼容桩/实连）端到端 | 验证 `qualityos-agent` 通过 028 远端/stdio MCP 发现 Playwright 工具 → 抓取无障碍树快照 + 截图附件（Q04）→ 经 `UI-Explore-Gen`（Q07）输出合规测试计划与脚本（Q03）完整跑通 |

### H3 · 双轨迁移与 CLI 实跑

- [ ] SQLite 与 PostgreSQL 双轨 `V31__qa_eval_and_mcp_kit.sql` 均通过迁移与外键索引验证（PG 时间列为 `TIMESTAMPTZ`）。
- [ ] 使用 Fat JAR 无 TTY 实跑 `qos-agent eval run` 与 `qos-agent mcp verify`，验证 JSON 输出结构与退出码语义。

### H4 · 全局红线核对

- [ ] Eval 批跑严格受并发信号量与总预算限制，不允许把模型配额或 DB 连接池打爆。
- [ ] 所有评测样本与裁判理由进日志前经脱敏与 CRLF 净化。

### H5 · 完成签收

- [ ] TC-Q09-01 ~ 06 全部自动化实跑全绿，输出 `acceptance-report.md` 并更新总索引。
- [ ] 全套 `Q01` – `Q09` 验收完成，QualityOS 智能体引擎（`qualityos-agent`）正式达到 v1.0.0 生产就绪标准。

# PRD-Q03：结构化输出与 JSON Schema 强约束契约

> **本 PRD 是干什么的**：彻底解决“大模型只吐自由文本、测开平台和 CI 流水线无法稳定解析”的核心痛点。在 `ProviderRequest`、`ReActLoop`、REST API 与 `qos-agent run` 全链路引入 **JSON Schema 强约束输出（Structured Output）**：优先透传底层模型原生 `response_format`，在 ReAct 终态使用 `json-schema-validator` 强制校验并在不合法时自动触发有界纠偏重试，同时预置 4 套测开高频标准 Schema（测试计划、测试用例集、失败归因报告、质量门禁裁决）。

---

## 1. 背景与目标

- **现状缺口**：当前 `ReActLoop` 终态仅返回 `String reply`，如果测试管理平台（`qualityos-hub`）或 CI 质量门禁想拿它自动生成用例入库、自动提 Bug、或者根据判定结果阻断合并，靠 Prompt 里写“请只返回 JSON”极易出现 Markdown 围栏污染、缺字段、枚举拼错或半截 JSON。
- **工程优势**：父 `pom.xml` 中已锁版本引入 `json-schema-validator:3.0.0`，零额外陌生依赖即可在内核层建立确定性校验护栏。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **核心模型与能力扩展（`qualityos-core`）**：
   - 新增 `OutputSchemaSpec(String name, String schemaVersion, String jsonSchema, boolean strict, int maxRepairAttempts)`（默认 `maxRepairAttempts = 2`，上限 3）。
   - `ProviderRequest` 新增可选字段 `OutputSchemaSpec outputSchema`（保留旧构造器兼容自由文本模式）。
   - `ModelCapability` 新增 `boolean supportsStructuredOutput`（区分“上游原生 JSON Schema 约束”与“仅提示词 + 本地校验兜底”）。
   - 新增 `StructuredOutputValidationException`（携带失败终态码 `terminalReason = "STRUCTURED_OUTPUT_INVALID"` 与校验错误路径；**不修改** 035 仅限正常 `COMPLETED` 停机的 `RunStopReason`）；`RecoveryAction` 枚举新增 `STRUCTURED_OUTPUT_REPAIR`。
   - `JsonSchemaValidator` 对入参自定义 Schema 强制执行 Draft 2020-12 元 Schema 校验、64 KiB 体积上限及 fail-closed 阻断外部 `$ref`（禁 `http:`/`https:`/`file:`，防 SSRF）。
2. **Provider 协议适配（`qualityos-provider`）**：
   - 当 `outputSchema != null` 且 `ModelCapability.supportsStructuredOutput == true` 时，在 OpenAI 兼容 / DashScope 请求中透传原生 `response_format: { type: "json_schema", ... }`（注意：当本轮仍有工具调用需要执行时，遵循上游协议规范在终态合成轮或兼容模式下安全下发，不与 Tool Calling 冲突）。
   - 当上游不支持原生结构化输出时，由 `PromptBuilder` 自动附加确定性 JSON Schema 约束指令，并交由内核校验器兜底。
3. **ReAct 终态校验与有界自纠环（`ReActLoop`）**：
   - 当模型给出无 `toolCalls` 的终态文本且运行携带 `outputSchema` 时：
     1. 自动剥离偶发的外层 ```` ```json ... ``` ```` 代码围栏（可配置开关，strict 模式下仅允许纯 JSON 或受控剥离并记审计）；
     2. 使用 `JsonSchemaValidator` 对输出做完整校验（必填项、类型、枚举、嵌套结构、附加字段）；
     3. 若校验失败且 `repairAttempt < maxRepairAttempts`，将**精准的 Schema 校验错误路径列表**作为纠偏消息回填给模型重试，每次纠偏在 `llm_calls` 独立记账（带 `recovery_action = STRUCTURED_OUTPUT_REPAIR`）；
     4. 超出上限仍不合法，终止运行并落 `FAILED / STRUCTURED_OUTPUT_INVALID`，错误明细携带最后一次校验失败字段路径，**绝不把坏 JSON 当成功结果返回给上游系统**。
4. **测开内置标准 Schema 注册表（`QaSchemaCatalog`）**：
   - 内置 4 套版本化标准 JSON Schema（通过名称直接引用，也支持调用方传自定义 Schema）：
     - `qa.test_plan.v1`（测试计划：测试范围、风险点、前置条件、场景矩阵）
     - `qa.test_cases.v1`（测试用例集：ID、标题、优先级、前置数据、步骤、确定性预期断言、标签）
     - `qa.failure_triage.v1`（失败归因：分类 `PRODUCT_BUG | TEST_SCRIPT_DRIFT | ENV_FLAKY | DATA_ISSUE`、置信度、根因证据、建议动作）
     - `qa.quality_gate.v1`（质量门禁裁决：`PASS | WARN | BLOCK`、阻断项列表、覆盖率与证据引用）
5. **API 与 CLI 透传**：
   - 在 `POST /api/v1/sessions/{id}/runs/stream`、`POST /api/v1/agents/{name}/session/runs/stream`、`POST /api/v1/sessions/{id}/messages` 以及新建同步端点 `POST /api/v1/runs`（带 `AccessAuthorizer` + `ProjectScopeRequestSupport`）和 `AGENT.md` frontmatter 中支持声明 `output_schema`（引用内置名或内联 Schema）；响应信封与 `RUN_TERMINAL` 事件附带结构化 `structuredOutput`（JSON 节点，而非转义字符串）。
   - `qos-agent run --schema qa.failure_triage.v1 --output json` 直接在结果 JSON 的 `structuredOutput` 字段输出已验通过的对象；Schema 校验最终失败时 CLI 返回专用非零退出码。

### 2.2 本期明确不做（Out of Scope）

- 不做复杂业务字段语义正确性校验（如“用例是否覆盖所有需求点”归 Q09 `qualityos-eval` 负责）。
- 不新增数据库表（复用现有 `runs` 与 `llm_calls` 表）。

---

## 3. 功能需求（FR）

- **FR-Q03-01（Schema 启动/入参强校验）**：提交的自定义 JSON Schema 本身语法非法时，在受理阶段直接返回 400（零模型调用）。
- **FR-Q03-02（工具调用与结构化终态兼容）**：Agent 在多轮 ReAct 中先正常调用多次工具（查日志、读代码、调 MCP），在最终回答轮才强制按 `OutputSchema` 校验并交付。
- **FR-Q03-03（有界自纠与审计可追溯）**：每次格式纠偏计入 `llm_calls` 独立记录（独立 token 与耗时），且绝不重放前面已经执行过的写类工具副作用。
- **FR-Q03-04（失败快不脏写上游）**：达到纠偏上限仍不合规时，运行必落 `RunStatus.FAILED` 且 `terminalReason=STRUCTURED_OUTPUT_INVALID`（不进入 `RunStopReason`），不允许以 `COMPLETED` 蒙混过关。
- **FR-Q03-05（普通对话零侵入）**：未指定 `outputSchema` 时，所有既有自由文本流式输出（018）和普通 Agent 行为 100% 保持不变。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态与架构门禁

- [ ] `mvn -B clean verify` 全绿；Schema 校验器在 `qualityos-core` 侧通过清晰抽象/受控依赖实现，不反向依赖 `provider` 或 `web`。

### H2 · 自动化验收用例矩阵（TC-Q03-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q03-01** | 合法结构化输出一次通过 | 指定 `qa.failure_triage.v1`，Mock 模型先调 1 次只读工具再输出合规 JSON：运行 `COMPLETED`、`structuredOutput` 为可反序列化对象、`llm_calls` 记录数 = 2（无额外纠偏轮） |
| **TC-Q03-02** | 非法 JSON 自动纠偏成功 | Mock 模型第 1 次终态漏填必填字段 `category` 且枚举拼错；内核自动回传缺失字段诊断；第 2 次返回合法 JSON：运行 `COMPLETED`、`llm_calls` 记入 `STRUCTURED_OUTPUT_REPAIR`、前序工具未重复执行（调用次数仍为 1） |
| **TC-Q03-03** | 超出纠偏上限明确失败 | Mock 模型连续 3 次输出非法 JSON（`maxRepairAttempts=2`）：总模型调用 = 3 次即停止，运行终态 `FAILED`、`terminalReason=STRUCTURED_OUTPUT_INVALID`、响应含校验失败路径，零 `COMPLETED` 事件 |
| **TC-Q03-04** | 非法入参 Schema 前置拒绝 | API / CLI 传入语法损坏的 JSON Schema 或未知内置 Schema 名：立即返回 400 / 非零退出码，`llm_calls` 增量 = 0 |
| **TC-Q03-05** | 4 套内置测开 Schema 契约自检 | 单元测试加载 `qa.test_plan.v1`、`qa.test_cases.v1`、`qa.failure_triage.v1`、`qa.quality_gate.v1` 四套元 Schema，各配正样本（必过）与缺字段/错枚举负样本（必拒）全部验证通过 |
| **TC-Q03-06** | CI CLI `qos-agent run --schema` 端到端 | Fat JAR 无 TTY 执行 `--schema qa.quality_gate.v1 --output json`：合规时退出码 0 且 stdout 可被 `jq`/Jackson 解析出 `structuredOutput.verdict`；纠偏耗尽时退出码非 0 且错误码明确 |

### H3 · 回归与联调验证

- [ ] 018 流式输出、020 原生工具往返、032 故障恢复（输出截断续写 + 结构化校验组合）全量回归通过。

### H4 · 全局红线核对

- [ ] 纠偏轮严格计入总迭代预算与总截止时间，绝不因纠偏突破 `deadline` 或触发无限循环。
- [ ] 工具调用结果与失败校验错误文本入日志前均经脱敏与 CRLF 净化。

### H5 · 完成签收

- [ ] TC-Q03-01 ~ 06 全部自动化实跑全绿，输出 `acceptance-report.md` 并更新总索引。

# 验收报告：PRD-Q03 结构化输出与 JSON Schema 强约束（`068-structured-output-contract`）

- **验收日期**：2026-12-29
- **对应 PRD**：`docs/requirements/qualityos/Q03-structured-output-contract.md`
- **验收状态**：✅ 全量门禁通过，自动化验收用例全部落地
- **Flyway 迁移**：**无**（复用既有运行与审计表，未新增任何 `V*.sql`）
- **分支**：`wychmod/orchestrate-specs-068-070`

---

## 1. 门禁实跑结果（`qualityos-*/target/**/TEST-*.xml` 口径）

执行命令（仓库根）：

```text
mvn -B spotless:apply && mvn -B clean verify
```

**退出码 0**，12 个 Reactor 模块全部 `SUCCESS`：

| 模块 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: |
| qualityos-core | 1026 | 0 | 0 | 0 |
| qualityos-tool | 421 | 0 | 0 | 0 |
| qualityos-web | 294 | 0 | 0 | 0 |
| qualityos-storage | 203 | 0 | 0 | 0 |
| qualityos-boot | 139 | 0 | 0 | 3 |
| qualityos-cli | 109 | 0 | 0 | 0 |
| qualityos-persona | 98 | 0 | 0 | 0 |
| qualityos-memory | 73 | 0 | 0 | 0 |
| qualityos-provider | 72 | 0 | 0 | 0 |
| qualityos-channel-cli | 57 | 0 | 0 | 0 |
| qualityos-knowledge | 28 | 0 | 0 | 0 |
| **合计（360 个 XML）** | **2520** | **0** | **0** | **3** |

拆分口径：

- **Surefire**：`2,505` 项（0 失败 / 0 错误 / skipped 2 —— PG 实库 `assumeTrue`）
- **Failsafe**：`15` 项（0 失败 / 0 错误 / skipped 1 —— PG 实库 `assumeTrue`）
- **合计 `2,520` 项**，较 Q02 基线 `2,464` **净增 56 项**

静态与安全门禁：Spotless、Checkstyle、阿里 P3C（PMD 6.55）、SpotBugs + Find Security Bugs、ArchUnit 全部通过。

前端：本 Feature 未改动 `qualityos-web/src/main/frontend/`，`v-html` 实际使用为 **0**（5 处命中均为注释中「不用 v-html」的说明）。

---

## 2. Harness 用例落点（TC-Q03-01 ~ TC-Q03-06）

| 用例 | 验证目标 | 自动化测试落点 | 结果 |
| --- | --- | --- | --- |
| **TC-Q03-01** | 1 次只读工具后直接给出合规 JSON → `COMPLETED`，结构化输出可读取，零纠偏轮，工具不重跑 | `ReActStructuredOutputTest#validOutputAfterOneToolCompletesWithoutRepair` | ✅ PASS |
| **TC-Q03-02** | 首轮非法 → 一次纠偏（归因 `STRUCTURED_OUTPUT_REPAIR`、工具不重跑、`sessions.messages_json` 不含非法草稿）后收尾 | `ReActStructuredOutputTest#invalidFirstDraftIsRepairedWithoutReplayingTools` | ✅ PASS |
| **TC-Q03-03** | 连续非法耗尽纠偏 → 抛 `STRUCTURED_OUTPUT_INVALID`，`RunStatus.FAILED`，绝不返回 `COMPLETED`；纠偏预算被 `maxIterations` 截断时同样失败 | `ReActStructuredOutputTest#exhaustedRepairFailsWithStructuredOutputInvalid` + `#repairBudgetLimitedByMaxIterationsStillFails` | ✅ PASS |
| **TC-Q03-04** | 非法 Schema 前置拒绝（未知内置名 / 语法损坏 / 外部 `$ref` / 超 64 KiB / 越界纠偏次数）：单元层 + REST 层 + CLI 层，且**零模型调用** | `QaSchemaCatalogTest`（`qualityos-core`）、`RunStructuredOutputApiTest`（`qualityos-web`，7 项）、`RunCommandSchemaTest`（`qualityos-cli`，8 项） | ✅ PASS |
| **TC-Q03-05** | 四套内置 QA Schema（`test_plan` / `test_cases` / `failure_triage` / `quality_gate`）正负样本契约自检 | `QaSchemaCatalogTest`（`qualityos-core`） | ✅ PASS |
| **TC-Q03-06** | CLI `--schema qa.quality_gate.v1 --output json` 合规 → 退出码 `0` 且 `structuredOutput.verdict` 可解析；纠偏耗尽 → 退出码 `5` + `STRUCTURED_OUTPUT_INVALID`；阶段 A 非法 Schema → 退出码 `2` | `RunCommandSchemaTest`（`qualityos-cli`，8 项） | ✅ PASS |

> 补充组合回归（不占 TC 编号）：`ReActStructuredOutputTest#runsWithoutSchemaKeepLegacyBehavior`（无 Schema 时 033 旧行为逐字不变）、`#truncatedThenContinuedTextIsValidatedAsOneDocument`、`#repairAfterTruncationKeepsItsOwnAttribution`（018/020/032 组合：`OUTPUT_TRUNCATED` → `CONTINUE_TRUNCATED` 后续写结果作为单一文档校验，且纠偏与续写各自保留归因）。

---

## 3. 关键实现与设计取舍

| 主题 | 决策 |
| --- | --- |
| Schema 引擎 | `com.networknt:json-schema-validator:3.0.0`（版本由父 POM `dependencyManagement` 统一）。其内部为 Jackson 3（`tools.jackson.*`），因此通过 `String` + `InputFormat.JSON` 桥接，再把已校验文本解析为 Jackson 2 `com.fasterxml.jackson.databind.JsonNode`，避免两套 Jackson 类型混杂 |
| `$ref` 安全 | fail-closed：屏蔽 `http:` / `https:` / `file:` 全部远程与本地文件引用，杜绝 Schema 变成 SSRF / 任意文件读取入口 |
| 方言与上限 | 强制 Draft 2020-12 元 schema 编译校验；单 Schema 正文上限 **64 KiB** |
| 终态语义 | **未**把 `STRUCTURED_OUTPUT_INVALID` 加入 `RunStopReason`（该枚举只服务 `COMPLETED` 停止原因，035 口径）；改为抛 `StructuredOutputValidationException` → `RunStatus.FAILED` + `terminalReason = "STRUCTURED_OUTPUT_INVALID"` |
| 纠偏 | 有界自纠（`maxRepairAttempts` 默认 2，上限 3），纠偏轮共享 `maxIterations` 与 `deadline`；**从不重跑已执行的工具**；非法草稿与纠偏反馈保持易失，不写入 `sessions.messages_json`，流式也不把非法草稿当正文发出 |
| 能力协商 | `ModelCapability.supportsStructuredOutput`；模型不支持时由 `PromptBuilder` 追加确定性 JSON Schema 指令，仍以本地校验兜底；支持时透传原生 `response_format`（同步 `OpenAiChatOptions` / `DashScopeResponseFormat.setJsonScheme`，以及 OpenAI 流式 `streamBody`） |
| 兼容性 | `ProviderRequest`、`ModelCapability`、`Profile`（17 参）、`SingleRunRequest`（13 参）、`SingleRunOutput`（18 参）、`StartRunRequest`（5 参）全部保留原构造器，新增字段走委派重载，历史单测零改动 |
| REST | `InvalidSchemaException` → `400`（消息净化且有界）；新增同步 `POST /api/v1/runs`，接入 `AccessAuthorizer.requireAuthenticated` + `ProjectScopeRequestSupport.reconcile`（头体冲突 400），响应携带 `structuredOutput`（`JsonNode`） |
| CLI | `--schema`（内置目录名或 ≤ 64 KiB 的 `.json` 文件），与 `--resume` 互斥；阶段 A 校验，失败在任何 Spring 启动之前以退出码 `2` 返回；读文件前先 `Files.size()` 判上限，避免先 OOM 再报超限 |

---

## 4. 改动文件清单

### 新增（`qualityos-core`）

- `src/main/java/com/qualityos/core/schema/`
  - `OutputSchemaSpec.java`、`StructuredOutputValidator.java`、`StructuredOutputValidationResult.java`
  - `StructuredOutputRepair.java`、`QaSchemaCatalog.java`
  - `InvalidSchemaException.java`、`StructuredOutputValidationException.java`
- `src/main/resources/schemas/qa/`
  - `qa.test_plan.v1.schema.json`、`qa.test_cases.v1.schema.json`
  - `qa.failure_triage.v1.schema.json`、`qa.quality_gate.v1.schema.json`
- `src/test/java/com/qualityos/core/schema/`（`QaSchemaCatalogTest` 等）
- `src/test/java/com/qualityos/core/react/ReActStructuredOutputTest.java`

### 新增（`qualityos-web` / `qualityos-cli`）

- `qualityos-web/.../api/dto/OutputSchemaRequest.java`、`SyncRunRequest.java`、`SyncRunView.java`
- `qualityos-web/src/test/java/com/qualityos/web/api/RunStructuredOutputApiTest.java`
- `qualityos-cli/src/test/java/com/qualityos/cli/command/RunCommandSchemaTest.java`

### 修改

| 模块 | 文件 |
| --- | --- |
| `qualityos-core` | `pom.xml`（新增 `json-schema-validator`）、`provider/ProviderRequest.java`、`provider/ModelCapability.java`、`profile/Profile.java`、`agent/AgentLoader.java`、`prompt/PromptBuilder.java`、`react/ReActLoop.java`、`recovery/RecoveryAction.java`、`recovery/ProviderRecoveryCoordinator.java`、`run/RunContext.java`、`run/RunCoordinator.java`、`run/SingleRunRequest.java`、`run/SingleRunOutput.java`、`run/SingleRunError.java`、`run/SingleRunExitCode.java`、`run/DefaultSingleRunService.java` |
| `qualityos-provider` | `ProvidersProperties.java`、`BuiltinModelCapabilities.java`、`ConfiguredModelCapabilityRegistry.java`、`SpringAiProviderServiceImpl.java` |
| `qualityos-web` | `GlobalExceptionHandler.java`、`api/RunApiController.java`、`api/SessionApiController.java`、`api/AgentApiController.java`、`api/AgentCallExecutor.java`、`api/dto/StartRunRequest.java`、`api/dto/SendMessageRequest.java`、`api/dto/ReplyView.java` |
| `qualityos-cli` | `command/RunCommand.java`、`run/SingleRunOutputWriter.java` |
| `qualityos-boot` | `react/ReactConfiguration.java` |
| 文档 | `specs/068-structured-output-contract/tasks.md`（T001–T021 全部勾选） |

---

## 5. 遗留项与说明

1. **无 Flyway 迁移**：本 Feature 完全复用既有运行与审计表，`V25` 仍是最新迁移；`V26` 起由后续 Feature（069）使用。
2. **`QualityOSProviders.ModelConfig` 的能力标注偏保守**：仅对确认支持 `json_schema` 的 OpenAI 兼容模型标 `supportsStructuredOutput = true`；未标注的模型走「提示词指令 + 本地强校验」路径，功能不受影响，只是少一次原生透传。
3. **`RunStopReason` 未扩展**：`STRUCTURED_OUTPUT_INVALID` 以 `terminalReason` 字符串表达，与 035 对 `RunStopReason` 的定义保持一致。
4. **门禁修复记录**：本轮门禁曾拦截两处阿里 P3C 违规（`RunCommand` 变量名 `notAPath`、魔法值 `128`）与一处 SpotBugs 死代码告警（`SpringAiProviderServiceImpl` 未调用的私有 `buildOptions` 重载），均已在提交前修正，未放宽任何规约。

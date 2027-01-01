# Data Model: Vue 3 测开调试控制台全功能补齐（Q10）

> 本特性**不新增任何数据库表或 Flyway 迁移**；下述为后端新增的 1 个组合只读响应 DTO 与前端 TypeScript 视图模型。

## 1. Backend Read-Only DTO（`EvalApiController`）

### `EvalDatasetDetailView`
| 字段 | 类型 | 必填 | 约束 / 说明 |
| --- | --- | --- | --- |
| `dataset` | `EvalDataset` | 是 | 评测集元信息（`datasetId`, `projectId`, `name`, `version`, `taskType`, `description`, `createdAt`） |
| `cases` | `List<EvalCase>` | 是 | 不可变副本，按入库顺序返回该评测集下全部题目（无题时为空数组 `[]`） |

### `EvalRunStore.listRuns` 查询参数约束
| 参数 | 类型 | 约束 |
| --- | --- | --- |
| `projectId` | `String` | 必填，来自已校验的 `ProjectContextHolder.current().projectId()` |
| `env` | `String` | 必填，来自已校验的 `ProjectContextHolder.current().env()` |
| `datasetId` | `String` | 可选，空白视为不过滤 |
| `limit` | `int` | 缺省 `50`，钳制区间 `[1, 200]` |

## 2. Frontend View Models (`src/types/api.ts` / `src/api/*.ts`)

### `WorkflowStartPayload`
- `vars?: string`（必须是合法 JSON 对象字符串，缺省 `"{}"`）
- `async?: boolean`（缺省 `true`）
- `maxTotalTokens?: number | null`（正整数）
- `maxTimeoutSeconds?: number | null`（正整数）
- `callbackUrl?: string | null`（可选 HTTPS/白名单 URL）

### `EvalDatasetView` & `EvalCaseView` & `EvalRunView` & `EvalRunDetailView`
- `EvalTaskType`: `'TEST_CASE_GEN' | 'FAILURE_TRIAGE' | 'AUTO_HEAL' | 'RISK_GATE'`
- `EvalGateStatus`: `'GATE_PASSED' | 'GATE_FAILED'`
- `EvalJudgeStatus`: `'SCORED' | 'SKIPPED' | 'JUDGE_ERROR'`
- `EvalCaseResultView`: `resultId`, `evalRunId`, `caseId`, `childRunId`, `passed`, `deterministicScore`, `judgeScore`, `judgeStatus`, `judgeDetailsJson`, `finalScore`, `schemaValid`, `requiredToolsHit`, `forbiddenToolViolations`, `totalTokens`, `durationMs`, `failureReasons`

### `QaKnowledgeDocumentView` & `QaKnowledgeSearchHitView`
- `QaDocType`: `'PRD_MARKDOWN' | 'OPENAPI_SPEC' | 'SQL_DDL' | 'DEFECT_HISTORY' | 'CODE_SUMMARY' | 'GENERIC'`
- `QaDocumentIngestPayload`: `sourceKey`（必填）、`docType`（必填）、`version`（可选）、`tags`（`string[]`）、`content`（必填）
- `QaKnowledgeSearchResultView`: `hits[]`, `degraded`（是否发生向量降级）, `degradeReason`

### `WebhookDeliveryView` & `TestEvidenceView`
- `WebhookDeliveryView`: `deliveryId`, `runId`, `callbackUrl`, `status`, `httpStatus`, `attemptCount`, `payloadJson`, `lastError`, `createdAt`, `updatedAt`
- `TestEvidenceView`: `evidenceId`, `runId`, `projectId`, `env`, `evidenceType`, `filename`, `contentType`, `sizeBytes`, `sha256`, `createdAt`

## 3. State Transitions

### 工作流运行控制按钮状态机
- `PENDING` / `RUNNING` → 启用「取消运行」、禁用「断点续跑」、激活 1.5s 轮询。
- `FAILED` / `CANCELLED` / `TIMED_OUT` / `BUDGET_EXCEEDED` → 停止轮询、隐藏「取消运行」、启用「断点续跑」。
- `SUCCEEDED` → 停止轮询、隐藏「取消运行」与「断点续跑」。

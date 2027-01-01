# Interface Contracts: Vue 3 测开调试控制台全功能补齐（Q10）

> 所有 HTTP 响应严格遵守 QualityOS 五字段信封：`{ code, message, data, timestamp, traceId }`（`traceId` 恒定输出）。

## 1. 新增后端只读接口（`EvalApiController`）

### 1.1 `GET /api/v1/eval/datasets/{datasetId}`
- **Headers**: `Authorization: Bearer <token>`、`X-QualityOS-Project`、`X-QualityOS-Env`
- **Authorization**: `AccessAuthorizer.requireAuthenticated` + `DefaultAccessAuthorizer.matchesProjectScope(principal, dataset.projectId(), active.env())`
- **Success (`200`)**:
  ```json
  {
    "code": 0,
    "message": "ok",
    "data": {
      "dataset": {
        "datasetId": "eds...",
        "projectId": "demo",
        "name": "login-golden-set",
        "version": "1.0",
        "taskType": "TEST_CASE_GEN",
        "description": "...",
        "createdAt": "2027-01-02T00:00:00Z"
      },
      "cases": [
        {
          "caseId": "ecs...",
          "datasetId": "eds...",
          "caseKey": "login-lockout",
          "prompt": "...",
          "expectedSchema": "qa.test_cases.v1",
          "requiredTools": ["search_qa_knowledge"],
          "forbiddenTools": ["send_notify"],
          "expectedKeywords": ["15分钟"],
          "rubricJson": "{\"criteria\":[{\"name\":\"coverage\",\"weight\":1.0}]}"
        }
      ]
    },
    "timestamp": "...",
    "traceId": "..."
  }
  ```
- **Errors**: `401`（未认证）、`403`（跨项目越权）、`404`（评测集不存在）。

### 1.2 `GET /api/v1/eval/runs`
- **Query Params**: `datasetId`（可选）、`limit`（可选，默认 `50`，最大 `200`）
- **Authorization**: `authorize(request, null)` 校验主体对当前 `(projectId, env)` 权限；仅查询该 `(projectId, env)` 的记录。
- **Success (`200`)**: `data` 为按 `startedAt DESC` 排序的 `EvalRun[]`（含 `evalRunId`, `datasetId`, `targetType`, `targetName`, `baselineEvalRunId`, `gateStatus`, `gateReasons`, `totalCases`, `passedCases`, `passRate`, `avgScore`, `avgTokens`, `forbiddenToolCount`, `startedAt`, `finishedAt`）。
- **Errors**: `401`（未认证）、`403`（无权访问目标项目/环境）。

## 2. 前端消费的既有后端接口契约映射

| 前端模块 | 后端端点 | 核心交互 |
| --- | --- | --- |
| `src/api/workflows.ts` | `POST /api/v1/workflows`、`POST /api/v1/workflows/{name}/runs`、`POST /api/v1/workflow-runs/{id}/cancel`、`POST /api/v1/workflow-runs/{id}/resume`、`GET /api/v1/workflows`、`GET /api/v1/workflow-runs`、`GET /api/v1/workflow-runs/{id}` | 启动、轮询、取消、续跑、注册自定义 YAML、列表筛选 |
| `src/api/evals.ts` | `GET/POST /api/v1/eval/datasets`、`GET /api/v1/eval/datasets/{id}`、`GET/POST /api/v1/eval/runs`、`GET /api/v1/eval/runs/{id}` | 题库导入与预览、发起评测、历史列表、基线与裁判详情 |
| `src/api/qaKnowledge.ts` | `GET/POST /api/v1/knowledge/documents`、`DELETE /api/v1/knowledge/documents/{docId}`、`POST /api/v1/knowledge/search` | 6 类测开文档 CRUD 与混合检索调试 |
| `src/api/webhooks.ts` | `GET /api/v1/webhooks/deliveries`、`POST /api/v1/webhooks/deliveries/{deliveryId}/replay` | 投递历史、载荷查阅、二次确认重放 |
| `src/api/evidence.ts` | `GET /api/v1/evidence`、`GET /api/v1/evidence/{evidenceId}/content`、`POST /api/v1/evidence` | 证据筛选、带 Bearer 鉴权的 Blob 灯箱预览/下载、手工上传 |
| `src/api/endpoints.ts` | `POST /api/v1/runs`、`POST /api/v1/runs/async` | 会话页附带 `outputSchema` 或提交异步长任务（含 `Idempotency-Key`） |

## 3. UI 安全与门禁契约

1. 门禁原因标准翻译映射：
   - `forbiddenToolCount` → `"存在禁用工具调用违规（红线拦截）"`
   - `passRateDrop` → `"通过率较基线下降超过 3%"`
   - `avgTokenIncrease` → `"平均 Token 消耗较基线上升超过 30%"`
2. 14 大测开域前缀集合（与 `McpContractHarness` 严格一致）：
   `case`、`design`、`git`、`ui`、`api`、`data`、`precision`、`perf`、`chaos`、`sec`、`obs`、`metrics`、`env`、`report`。
3. 证据下载与图片预览严禁将 Bearer Token 拼入 URL；一律通过 `fetch` 携带请求头转 `Blob URL` 并在弹窗销毁时 `revokeObjectURL`。

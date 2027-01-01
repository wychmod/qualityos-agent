# Research & Technical Decisions: Vue 3 测开调试控制台全功能补齐（Q10）

## Decision 1: 评测列表与题目详情的后端最小补齐方案
- **Decision**: 在 `EvalRunStore` / `EvalEngine` / `JpaEvalStore` / `EvalApiController` 新增 `GET /api/v1/eval/datasets/{datasetId}`（返回 `{ dataset, cases }`）与 `GET /api/v1/eval/runs?datasetId=&limit=50`（按 `started_at DESC` 排序、`limit` 钳制在 `1..200`）。
- **Rationale**: V31 数据库表 `qa_eval_datasets`、`qa_eval_cases`、`qa_eval_runs` 已含全部所需列（含 `project_id`、`env`、`dataset_id`、`started_at`），无需 V32 迁移；若不补这两个接口，前端用户必须靠手抄 `evalRunId` 才能选基线，体验断裂。
- **Alternatives considered**: 仅用 `localStorage` 缓存前端发起过的 `evalRunId`——被拒绝，因为 CLI 或 CI 跑出来的评测记录和跨浏览器访问将完全不可见。

## Decision 2: 异步工作流状态刷新机制
- **Decision**: 前端启动异步工作流后，以 `1500ms` 间隔轮询 `GET /api/v1/workflow-runs/{workflowRunId}`，检测到终态（`SUCCEEDED` / `FAILED` / `CANCELLED` / `TIMED_OUT` / `BUDGET_EXCEEDED`）或组件卸载/切换项目时立即清理定时器。
- **Rationale**: 后端工作流引擎当前未暴露独立 SSE 流，轻量轮询零后端改动且无长连接泄漏风险；同时支持手动点击刷新。
- **Alternatives considered**: 新增工作流 SSE 推送端点——推迟，避免扩大 Q10 后端改动面。

## Decision 3: 测开领域知识库与既有通用知识库的共存方式
- **Decision**: 在 `/knowledge` 页面顶部使用双 Tab（「测开领域知识库 (QA RAG)」默认激活 + 「通用知识库」），独立调用 `/api/v1/knowledge/*` 与 `/api/v1/knowledge-bases/*`。
- **Rationale**: 后端 `QaKnowledgeApiController` 与 063 `KnowledgeApiController` 是两套并行端点，双 Tab 既让测开高频场景一步直达，又确保旧通用库零回归。
- **Alternatives considered**: 新建 `/qa-knowledge` 独立路由——被拒绝，会导致侧栏出现两个叫“知识库”的菜单项引起困惑。

## Decision 4: 测试证据内容预览的鉴权安全方案
- **Decision**: 前端预览图片或下载证据时，使用 `fetch` 通过 `api/client.ts` 携带 `Authorization` / `X-QualityOS-Project` / `X-QualityOS-Env` 获取 `Blob`，生成临时 `URL.createObjectURL(blob)` 供 `<img>` 灯箱或 `<a download>` 使用，关闭弹窗时立即 `URL.revokeObjectURL`。
- **Rationale**: 直接写 `<img src="/api/v1/evidence/.../content">` 无法携带 Bearer Token 请求头，在启用鉴权时会报 `401`；通过 `fetch -> Blob` 既严格遵守 Bearer 鉴权，又绝不把 Token 拼进 URL 查询参数。
- **Alternatives considered**: URL Query 传 Token——严格禁止（违反安全红线，会泄露进访问日志与浏览器历史）。

## Decision 5: MCP 自定义请求头在前端的脱敏口径
- **Decision**: 前端仅展示 `headers` 的键名列表（如 `X-MCP-Readonly`、`X-MCP-Toolsets`），对于值含 `env:` / `config:` 或键名含 `token` / `secret` / `key` / `auth` / `cookie` 的项一律掩码为 `••••••`，仅对白名单安全开关值（如 `X-MCP-Readonly=true`）展示原文或统一只显键名+掩码指示。
- **Rationale**: 与 028 零凭据泄露契约保持一致。

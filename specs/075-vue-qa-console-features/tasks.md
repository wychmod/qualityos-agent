# Tasks: Vue 3 测开调试控制台全功能补齐（Q10）

**Input**: Design documents from `specs/075-vue-qa-console-features/`  
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/vue-qa-console-contract.md`  
**Organization**: 按后端只读基础补齐 → 前端 API/工具基础层 → 4 个独立 User Story → 收尾构建与全量门禁组织，每条任务附带精确文件路径。

---

## Phase 1: Setup & Backend Read-Only Query Extension（TC-Q10-01）

**Purpose**: 补齐评测集详情（含题目）与评测运行历史列表两个轻量只读端点，不新增数据库表迁移。

- [ ] T001 Extend `EvalRunStore` with `List<EvalRun> listRuns(String projectId, String env, String datasetId, int limit)` in `qualityos-core/src/main/java/com/qualityos/core/eval/EvalRunStore.java`
- [ ] T002 Extend `EvalEngine` with `List<EvalCase> listCases(String datasetId)` and `List<EvalRun> listRuns(String projectId, String env, String datasetId, int limit)` in `qualityos-core/src/main/java/com/qualityos/core/eval/EvalEngine.java`
- [ ] T003 Implement `listRuns` ordered by `started_at DESC` with `limit` clamped to `1..200` (filtering by `projectId`, `env`, optional `datasetId`, no `synchronized` around JDBC) in `qualityos-storage/src/main/java/com/qualityos/storage/eval/JpaEvalStore.java`
- [ ] T004 Implement `listCases` and `listRuns` delegation (and update any in-memory test `EvalRunStore` stubs across tests if needed) in `qualityos-eval/src/main/java/com/qualityos/eval/QaEvalEngineImpl.java`
- [ ] T005 Add `GET /api/v1/eval/datasets/{datasetId}` (returning `EvalDatasetDetailView(dataset, cases)`) and `GET /api/v1/eval/runs` (query params `datasetId`, `limit`) with strict `AccessAuthorizer` + `matchesProjectScope` checks in `qualityos-web/src/main/java/com/qualityos/web/api/EvalApiController.java`
- [ ] T006 [P] Add JUnit 5 MockMvc test `EvalApiQuerySecurityTest` covering 200 dataset+cases, 200 runs DESC order & limit cap, 401 unauthenticated, 403 cross-project, and 404 missing dataset in `qualityos-web/src/test/java/com/qualityos/web/api/EvalApiQuerySecurityTest.java`

**Checkpoint**: `mvn -B -pl qualityos-core,qualityos-storage,qualityos-eval,qualityos-web -am test -Dtest=EvalApiQuerySecurityTest` 通过。

---

## Phase 2: Foundational Frontend API & Shared Utilities

**Purpose**: 建立前端共享工具函数、类型定义、路由与 5 个新/扩展 API 客户端，为 US1–US4 并行实现扫清障碍。

- [ ] T007 [P] Create shared pure utility module with gate-reason Chinese translations (`forbiddenToolCount`/`passRateDrop`/`avgTokenIncrease`), baseline delta formatter, 14-domain MCP prefix classifier (`case|design|git|ui|api|data|precision|perf|chaos|sec|obs|metrics|env|report`), MCP header secret masking, and builtin workflow `vars` presets in `qualityos-web/src/main/frontend/src/utils/qaConsole.ts`
- [ ] T008 [P] Extend `src/api/workflows.ts` with `registerWorkflow`, `startWorkflow`, `cancelWorkflowRun`, `resumeWorkflowRun`, and optional status/workflowName query params on `listWorkflowRuns` in `qualityos-web/src/main/frontend/src/api/workflows.ts`
- [ ] T009 [P] Create `src/api/evals.ts` wrapping `listEvalDatasets`, `getEvalDatasetDetail`, `importEvalDataset`, `listEvalRuns`, `startEvalRun`, and `getEvalRunDetail` in `qualityos-web/src/main/frontend/src/api/evals.ts`
- [ ] T010 [P] Create `src/api/qaKnowledge.ts` wrapping `listQaDocuments`, `ingestQaDocuments`, `deleteQaDocument`, and `searchQaKnowledge` (`/api/v1/knowledge/*`) in `qualityos-web/src/main/frontend/src/api/qaKnowledge.ts`
- [ ] T011 [P] Create `src/api/webhooks.ts` and `src/api/evidence.ts` (including Bearer-authenticated `fetchEvidenceBlob` returning `Blob` without putting tokens in URL) in `qualityos-web/src/main/frontend/src/api/webhooks.ts` and `qualityos-web/src/main/frontend/src/api/evidence.ts`
- [ ] T012 [P] Register `/evals` route (`EvalPage.vue`), add 「评测中心」 navigation item, and add zh/en i18n keys for Q10 pages in `qualityos-web/src/main/frontend/src/router/index.ts`, `qualityos-web/src/main/frontend/src/components/AdminLayout.vue`, `qualityos-web/src/main/frontend/src/i18n/messages/zh.ts`, and `qualityos-web/src/main/frontend/src/i18n/messages/en.ts`

---

## Phase 3: User Story 1 - 工作流全生命周期交互控制（Priority: P1）

**Goal**: 将 `/workflows` 从只读升级为支持启动、异步轮询、取消、断点续跑、注册自定义 YAML 与节点下钻的交互操作台。  
**Independent Test**: 可启动内置工作流并看到轮询更新；运行中可取消、终态可续跑；可复制内置模板注册新版本，非法 YAML 内联报错且不丢稿。

- [ ] T013 [P] [US1] Create `WorkflowStartDrawer.vue` with JSON `vars` validation, builtin preset quick-fill, `async` toggle (default true), collapsible budget (`maxTotalTokens`, `maxTimeoutSeconds`, `callbackUrl`), and loading submit lock in `qualityos-web/src/main/frontend/src/components/WorkflowStartDrawer.vue`
- [ ] T014 [P] [US1] Create `WorkflowRegisterDrawer.vue` with YAML editor, 6 builtin template clone buttons, and inline 400/403 error display preserving unsaved YAML in `qualityos-web/src/main/frontend/src/components/WorkflowRegisterDrawer.vue`
- [ ] T015 [US1] Upgrade `WorkflowsPage.vue` to wire Start/Register drawers, status & workflowName filters, 1.5s active-run polling with cleanup on unmount/scope switch, Cancel (with `ConfirmDialog`) & Resume actions by run state machine, structured node output JSON preview, and `childRunId` links to `/operations` & `/audit` in `qualityos-web/src/main/frontend/src/pages/WorkflowsPage.vue`

---

## Phase 4: User Story 2 - Agent 评测中心与回归门禁看板（Priority: P1）

**Goal**: 新增 `/evals` 完整覆盖评测集管理、基线与裁判评测启动、门禁裁决与逐题打分明细。  
**Independent Test**: 导入评测集并预览题目；下拉选基线与可选 `qa-judge` 发起评测；门禁横幅、4 KPI 及逐题裁判细节正确渲染。

- [ ] T016 [P] [US2] Create `EvalImportDrawer.vue` supporting dual-tab JSON paste/file upload (with built-in "填充登录示例" quick-fill) and dynamic visual case form builder (`taskType`, `expectedSchema`, `requiredTools`, `forbiddenTools`, `expectedKeywords`, `rubricJson`) in `qualityos-web/src/main/frontend/src/components/EvalImportDrawer.vue`
- [ ] T017 [P] [US2] Create `EvalStartDrawer.vue` loading targets dynamically from `/api/v1/profiles` or `/api/v1/workflows`, listing historical `baselineEvalRunId` runs in a dropdown, supporting optional `judgeProfile` (with explicit 0-cost `SKIPPED` hint when blank), and optional `maxTotalTokens` in `qualityos-web/src/main/frontend/src/components/EvalStartDrawer.vue`
- [ ] T018 [US2] Implement `EvalPage.vue` with dataset list & case preview panel, historical eval run list, Gate Verdict Hero Banner (`GATE_PASSED` / `GATE_FAILED` + translated reasons), 4 KPI cards with baseline delta, expandable per-case table showing deterministic assertions + parsed `judgeDetailsJson` criteria/deductions + `childRunId` audit links, and `refreshTick` scope-switch reload in `qualityos-web/src/main/frontend/src/pages/EvalPage.vue`

---

## Phase 5: User Story 3 - 测开领域知识库工作台（Priority: P2）

**Goal**: 在 `/knowledge` 增加「测开领域知识库 (QA RAG)」主 Tab，同时零回归保留既有通用知识库 Tab。  
**Independent Test**: 在测开 Tab 导入/筛选/删除文档并测试混合检索得分与降级提示；切回通用 Tab 原有建库与检索完好。

- [ ] T019 [US3] Add dual-tab segmented switcher (`测开领域知识库 (QA RAG)` default / `通用知识库`) and implement QA document list with `QaDocType` / `version` / `sourceKey` filters, drag-and-drop file ingest drawer (auto-inferring `docType` from `.sql`/`openapi`/`.md`), delete confirmation, and online hybrid search debugger (with relevance score bar & degradation notice) in `qualityos-web/src/main/frontend/src/pages/KnowledgePage.vue`

---

## Phase 6: User Story 4 - 异步长任务、Webhook 重放、测试证据、会话 Schema 与 MCP 视图（Priority: P2）

**Goal**: 打通 `/operations` 三 Tab、`/sessions` 结构化输出与异步提交、`/tools` MCP 自定义头脱敏与 14 域徽章。  
**Independent Test**: Webhook 载荷查看与重放、图片证据灯箱预览与下载、会话选 Schema 格式化 JSON、MCP 自定义头脱敏与域徽章全部可用。

- [ ] T020 [P] [US4] Create `EvidencePreviewModal.vue` using Bearer-authenticated `Blob URL` for image lightbox preview, text/JSON read-only preview, SHA-256 copy button, and `URL.revokeObjectURL` cleanup on close in `qualityos-web/src/main/frontend/src/components/EvidencePreviewModal.vue`
- [ ] T021 [US4] Upgrade `OperationsPage.vue` into 3 tabs (`运行详情` / `Webhook 投递` with payload JSON viewer & confirmed replay / `测试证据归档` with filters, preview modal, download, and manual upload) wired to `refreshTick` in `qualityos-web/src/main/frontend/src/pages/OperationsPage.vue`
- [ ] T022 [US4] Enhance `SessionsPage.vue` and `src/api/endpoints.ts` with 5 built-in QA `outputSchema` selector (`qa.test_plan.v1`, `qa.test_cases.v1`, `qa.failure_triage.v1`, `qa.quality_gate.v1`, `eval.judge_score.v1`), formatted JSON vs raw view toggle with copy button, and "提交为异步长任务" (`POST /api/v1/runs/async` with `Idempotency-Key`) in `qualityos-web/src/main/frontend/src/pages/SessionsPage.vue` and `qualityos-web/src/main/frontend/src/api/endpoints.ts`
- [ ] T023 [US4] Enhance `ToolsPage.vue` MCP server cards to display `(projectId, env)` scope badge, masked custom `headers` keys (`qaConsole.ts`), and 14-domain QA prefix badges on MCP tools in `qualityos-web/src/main/frontend/src/pages/ToolsPage.vue`

---

## Phase 7: Polish, Automated Tests, Static Build & Full Harness Verification

- [ ] T024 [P] Add frontend unit test suite `qa-console.test.mjs` validating gate reason translations, baseline delta math, 14-domain prefix detection, MCP header secret masking, workflow vars JSON validation, and button state transitions in `qualityos-web/src/main/frontend/scripts/qa-console.test.mjs`
- [ ] T025 Run `npm ci && npm run test && npm run build` in `qualityos-web/src/main/frontend/` and verify static bundle output in `qualityos-web/src/main/resources/static/admin/`
- [ ] T026 Run `mvn -B spotless:apply && mvn -B clean verify`, verify Surefire/Failsafe XML totals (0 failures, 0 errors), and run offline smoke check `py -3 examples/quickstart/verify.py qualityos-boot/target/qualityos-boot-0.2.0.jar`
- [ ] T027 Write `specs/075-vue-qa-console-features/acceptance-report.md` recording commit hash, XML test totals, and `TC-Q10-01` ~ `TC-Q10-08` evidence, and mark Q10 checked in `docs/requirements/qualityos/README.md`

---

## Dependencies & Execution Order

- **Phase 1 (T001–T006)** 与 **Phase 2 (T007–T012)** 可并行启动；T005 依赖 T001–T004。
- **US1 (Phase 3)**、**US2 (Phase 4)**、**US3 (Phase 5)**、**US4 (Phase 6)** 在 Phase 2 完成后均可并行推进；US2 联调依赖 Phase 1 完成。
- **Suggested MVP Scope**: Phase 1 + Phase 2 + Phase 3 (US1 工作流交互) + Phase 4 (US2 评测中心)。

# 验收报告：`075-vue-qa-console-features`（PRD-Q10 Vue 测开控制台全功能补齐）

- **Feature**：`075-vue-qa-console-features` / `PRD-Q10`
- **日期**：2027-01-02
- **分支**：`main`
- **验收结论**：**PASS（H1–H5 全门禁通过）**

---

## 1. 交付范围总结

### 1.1 后端增量（2 个只读评测查询接口，零 Flyway 迁移）
- `qualityos-core`：`EvalRunStore.listRuns(projectId, env, datasetId, limit)`、`EvalEngine.listCases(datasetId)`、`EvalEngine.listRuns(...)`
- `qualityos-storage`：`EvalRunRepository`、`JpaEvalStore.listRuns(...)`（按 `startedAt DESC` 排序，条数裁剪在 `1..200`）
- `qualityos-eval`：`QaEvalEngineImpl.listCases` / `listRuns`
- `qualityos-web`：`EvalApiController` 新增：
  - `GET /api/v1/eval/datasets/{datasetId}` → 返回 `{ dataset, cases }`（强项目隔离：跨项目 403、不存在 404、未认证 401）
  - `GET /api/v1/eval/runs?datasetId=&limit=50` → 返回当前 `(projectId, env)` 历史评测列表
- 安全自动化用例：`EvalApiQuerySecurityTest`（2/2 PASS）

### 1.2 前端测开全能力补齐（直接基于 Q11 `--qos-*` 令牌构建）
- **交互式测开工作流工作台（`/workflows`）**：`WorkflowsPage.vue` + `WorkflowStartDrawer.vue` + `WorkflowRegisterDrawer.vue` + `src/api/workflows.ts`
  - 6 条内置测开流水线启动（含预置 `vars` 模板、JSON 对象校验、异步执行、预算与回调配置）、2.5s 自动轮询直至终态、运行中取消、失败/取消续跑、自定义 YAML 工作流注册。
- **Agent 评测与回归门禁中心（`/evals`）**：`EvalPage.vue` + `EvalImportDrawer.vue` + `EvalStartDrawer.vue` + `src/api/evals.ts`
  - 评测集列表与题目明细抽屉、导入黄金题库（含示例模板）、发起评测（Agent/Workflow 目标、可选基线对比、可选 AI 裁判 Profile、Token 预算）、门禁红线中文翻译、基线 Δ 对比与逐题详情展开。
- **测开领域知识库（`/knowledge`）**：`KnowledgePage.vue`（双视图切换：`测开领域知识库 (QA RAG)` 默认 + 保留原有`通用知识库`）+ `QaKnowledgePanel.vue` + `src/api/qaKnowledge.ts`
  - 按 `QaDocType` 上传文档、项目隔离列表、删除保护、`topK + docTypes` 混合召回调试。
- **运行运维、Webhook 投递与测试证据归档（`/operations`）**：`OperationsPage.vue`（三标签：`运行详情` / `Webhook 投递` / `测试证据归档`）+ `EvidencePreviewModal.vue` + `src/api/webhooks.ts` + `src/api/evidence.ts`
  - Webhook 固化载荷查看与失败重放；证据列表（SHA-256 摘要复制 + 带 Bearer 鉴权的 Blob 安全下载与图片/文本预览，零 URL 拼接 Token）。
- **会话工作台增强（`/sessions`）**：`SessionsPage.vue` + `src/api/endpoints.ts`
  - 5 个内置 QA 结构化契约下拉选择、助手 JSON 响应自动识别与`格式化 JSON / 原始视图`一键切换、异步长任务一键提交（`POST /api/v1/runs/async` + 跳转 `/operations?runId=...`）。
- **工具与 MCP 管理增强（`/tools`）**：`ToolsPage.vue` + `src/api/endpoints.ts`
  - 展示已配置 MCP 服务卡片（传输类型、`projectId / targetEnv` 作用域、脱敏自定义 HTTP Headers）与 14 域测开 MCP 协议徽标。

---

## 2. Harness H1–H5 实跑结果

| 门禁层 | 验证命令 / 检查项 | 实跑结果 |
| --- | --- | --- |
| **H1 · 静态与架构门禁** | `mvn -B spotless:check` + Checkstyle + 阿里 P3C PMD 6.55 + SpotBugs + Find Security Bugs + ArchUnit | **PASS**（0 违规、0 BugInstance） |
| **H2 · 后端自动化测试** | `mvn -B verify`（XML 汇总口径 `qualityos-*/target/{surefire,failsafe}-reports/TEST-*.xml`） | **PASS**：Surefire **2,735** + Failsafe **15** = **2,750**（0 Failures, 0 Errors, 4 Skipped；含 `EvalApiQuerySecurityTest` +2 与 `JpaEvalStoreListRunsTest` +1） |
| **H2 · 前端自动化测试** | `npm run test`（含 `scripts/qa-console.test.mjs` 10 项回归与 API 契约断言） | **PASS**：**56 / 56**（0 Fail） |
| **H3 · 前端类型与打包** | `vue-tsc --noEmit && vite build` | **PASS**（0 TS 错误，209 modules 构建至 `qualityos-web/src/main/resources/static/admin/**`，零外部 CDN） |
| **H4 · 端到端冒烟与契约** | `py -3 examples/quickstart/verify.py qualityos-boot/target/qualityos-boot-0.2.0.jar` | **PASS**：`OpenAPI paths=108`（+2），CLI/Web/Memory/DB 审计全绿；前端全量源码零 `v-html`、零 `eval()`、零 URL Token 透传 |
| **H5 · 验收留证** | 本验收报告 + 更新 `docs/requirements/qualityos/README.md` | **PASS** |

---

## 3. 验收用例矩阵（TC-Q10）

| 用例编号 | 覆盖能力 | 自动化验证载体 | 结果 |
| --- | --- | --- | --- |
| `TC-Q10-01` | 评测集详情（含题目）与历史运行列表查询及跨项目 403 / 未认证 401 / 不存在 404 | `EvalApiQuerySecurityTest`（2 tests） | PASS |
| `TC-Q10-02` | QA Schema、6 种文档类型、14 域 MCP 识别与 Header 脱敏 | `scripts/qa-console.test.mjs` | PASS |
| `TC-Q10-03` | 评测门禁原因翻译、基线 Δ 计算、工作流 JSON 校验与终态判定 | `scripts/qa-console.test.mjs` | PASS |
| `TC-Q10-04` | 知识库双视图文案完整性与安全约束（零 `v-html` / 零 `eval`） | `scripts/knowledge.test.mjs` + `scripts/qa-console.test.mjs` | PASS |
| `TC-Q10-05` | 内嵌控制台资源路由、QualityOS favicon 品牌校验与 OpenAPI 108 路径 | `AdminConsoleConfigurationTest` + `verify.py` | PASS |
| `TC-Q10-06` | `JpaEvalStore.listRuns` 真实 SQLite/JPA 项目隔离、倒序与过滤 | `JpaEvalStoreListRunsTest`（1 test） | PASS |

---

## 4. 独立空白上下文审查修复留痕（14/14 全部闭环）
- **P0（2 项）**：修正 `evidence.ts` 路径为复数 `/evidences`；`TestEvidenceView` 与 `EvidencePreviewModal` 全面对齐 `mimeType` / `evidenceId` / `caseId` / `buildId`，彻底消除文本预览 `TypeError`。
- **P1（7 项）**：对齐 `WebhookDeliveryStatus` 6 态与 `WebhookDeliveryView` 真实字段（重放仅对 `DEAD_LETTER`/`FAILED_SANDBOX` 开放）；`AuditPage.vue` 新增按 `runId` 模式并自动读取 `route.query` 下钻；`QaKnowledgePanel` 对齐 `degradedMode === 'LEXICAL_ONLY'` 与 `chunkCount`/`sha256`；`ToolsPage` 对齐 `McpServerView.env` 与脱敏认证头引用；`WorkflowsPage` 续跑与刷新保留活跃轮询；`OperationsPage` 切换作用域清理非活动 Tab 缓存；`SessionsPage` 选择 QA Schema 时无令牌亦走流式契约路径。
- **P2（5 项）**：`EvidencePreviewModal` / `WorkflowsPage` / `EvalPage` 补齐请求代次与 `ObjectURL` 清理保护；`SessionsPage` 异步提交禁纯图/带图提示；`KnowledgePage` 响应 `refreshTick` 并卸载清理 `setTimeout`；补齐 `JpaEvalStoreListRunsTest` 真实 SQLite 存储测试。

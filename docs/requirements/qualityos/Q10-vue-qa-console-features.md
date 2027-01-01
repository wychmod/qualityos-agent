# PRD-Q10：Vue 3 测开调试控制台全功能补齐（工作流交互、评测中心、测开知识库、异步与证据）

> **本 PRD 是干什么的（一句话总结）**：将 `Q03`–`Q09` 已在后端交付、但当前内嵌 Vue 3 管理台（`/admin/`）处于“只读”或“缺失页面”的五大测开核心能力——**工作流全生命周期交互、Agent 评测与回归门禁中心、测开领域知识库工作台、异步长任务/Webhook 重放/测试证据归档、以及对话结构化输出与 MCP 视图增强**——完整补齐到前端界面，让测开人员无需反复切换 Swagger UI / curl 即可在浏览器一站式完成日常调试与验证；同时补齐 2 个极轻量的后端只读查询接口（评测运行列表、评测集题目明细）支撑页面闭环。

---

## 1. 背景与现状差距审计（RE 结论）

截至 `Q09` 验收完成（Flyway V31，107 个 OpenAPI 端点），`qualityos-agent` 后端已具备完整的测开引擎能力，但内嵌 Vue 3 控制台（`qualityos-web/src/main/frontend/`，当前 16 个页面）存在以下明显断层：

| 能力域 | 后端已有 REST 端点 | 当前 Vue 页面现状 | 核心体验缺口 |
| --- | --- | --- | --- |
| **Q07 确定性工作流** | `POST /api/v1/workflows`、`POST /api/v1/workflows/{name}/runs`、`POST .../cancel`、`POST .../resume`、`GET /api/v1/workflows`、`GET /api/v1/workflow-runs/{id}` | `/workflows`（`WorkflowsPage.vue`）明确标为**只读** | 只能看列表和静态节点；无法在页面启动工作流、传 `vars`、取消/断点续跑、注册或编辑自定义 YAML |
| **Q09 Agent 评测与门禁** | `POST/GET /api/v1/eval/datasets`、`POST /api/v1/eval/runs`、`GET /api/v1/eval/runs/{id}` | **完全缺失独立页面** | 无法可视化导入黄金题库、发起评测、选基线对比、启用 `qa-judge` 裁判、查看门禁通过/失败原因与逐题打分 |
| **Q08 测开领域知识库** | `POST/GET /api/v1/knowledge/documents`、`DELETE .../documents/{docId}`、`POST /api/v1/knowledge/search` | `/knowledge`（`KnowledgePage.vue`）仅对接 063 通用库 `/api/v1/knowledge-bases` | 无法按 `QaDocType`（PRD/OpenAPI/DDL/历史缺陷等）、`version`、`tags` 导入与混合检索调试 |
| **Q05 异步运行、Webhook 与测试证据** | `POST /api/v1/runs/async`、`GET /api/v1/webhooks/deliveries`、`POST .../{deliveryId}/replay`、`GET/POST /api/v1/evidence`、`GET .../{id}/content` | `/operations` 仅展示普通运行详情；无 Webhook 与证据入口 | 无法查看 Webhook 投递失败详情并一键重放；无法预览/下载归档的截图、日志与测试证据 |
| **Q03 结构化输出 & MCP 自定义头** | `RunApiController` 支持 `outputSchema`；`McpServerDefinition` 支持 `headers` | `/sessions` 无 Schema 选择器与 JSON 格式化视图；`/tools` 未展示 MCP `headers` 摘要与域标签 | 测开无法直接在会话页测试 `qa.test_cases.v1` 等 5 套 Schema 强约束效果 |

**额外发现的 2 个轻量后端只读接口缺口**（影响前端评测中心闭环，本 PRD 一并纳入）：
1. `EvalApiController` 当前缺少 **`GET /api/v1/eval/runs`**（按当前 `(projectId, env)` 与可选 `datasetId` 倒序分页列出历史评测运行），导致前端无法渲染“历史评测列表”与“基线运行下拉选择器”。
2. `EvalApiController` 当前缺少 **`GET /api/v1/eval/datasets/{datasetId}`**（返回评测集详情 + 题目列表 `cases`），导致前端无法预览已导入评测集内的题目内容。

---

## 2. 产品定位与非目标边界

- **目标定位**：`qualityos-agent` 内嵌 Vue 控制台定位于 **“测开工程师桌边一站式可视化调试与运维控制面”**，覆盖单机/小团队高频测开调试场景，构建产物随 `qualityos-boot-0.2.0.jar` 零依赖内嵌发布。
- **明确非目标（留给后续独立的 `qualityos-hub` 平台）**：
  - 不做多层级需求/用例目录树、多人评审流与测试计划排期（归属 `qualityos-hub`）。
  - 不做复杂拖拽连线式低代码画布编辑器（工作流编辑采用**结构化 YAML 编辑器 + 预设模板 + 后端校验错误行提示**，更贴合测开工程习惯且零重型依赖）。
  - 不引入完整多租户 RBAC 组织架构管理。
  - **本 PRD 聚焦功能与交互逻辑补齐**；视觉风格、双主题 Token 与全局美化重构由姊妹文档 **[PRD-Q11](./Q11-vue-console-ui-redesign.md)** 承载（实施时建议先做 Q11 Token 与框架底座，或按 Spec-Kit 分两阶段无缝衔接）。

---

## 3. 功能需求详细规格

### F1 · 工作流交互控制台升级（`/workflows`）

将现有只读 [WorkflowsPage.vue](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/pages/WorkflowsPage.vue) 升级为完整的工作流调试操作台：

1. **启动工作流（抽屉/弹窗 `StartWorkflowDrawer`）**：
   - 支持从定义卡片点击 **「运行」**，打开启动抽屉。
   - **入参表单**：
     - `vars`：JSON 对象编辑器（自动校验合法 JSON 对象；对已知内置工作流自动预填示例变量，如 `CI-Failure-Triage` 预填 `{"buildId":"ci-demo-001"}`、`UI-Explore-Gen` 预填 `{"targetUrl":"https://example.com"}`）。
     - 执行模式开关：`异步执行 (async)`（默认推荐开启，防止长任务阻塞 HTTP；开启后自动轮询运行状态直至终态）。
     - 预算覆写（可折叠高级选项）：`maxTotalTokens`、`maxTimeoutSeconds`、`callbackUrl`。
   - 提交调用 `POST /api/v1/workflows/{name}/runs`，成功后自动选中该 `workflowRunId` 展开详情并启动轮询（终态自动停止轮询）。
2. **注册 / 更新自定义工作流（抽屉 `RegisterWorkflowDrawer`）**：
   - 顶栏提供 **「注册工作流」** 按钮；支持两种起稿方式：从空白模板开始，或**一键复制 6 条内置工作流之一作为起稿模板**。
   - 文本区支持等宽字体编辑 YAML；点击提交调用 `POST /api/v1/workflows`。
   - 若后端返回 `400` 校验失败（环路、未知节点类型、缺失入口节点等）或 `403`（非管理员令牌），在抽屉内联展示清晰错误原因，不丢失已编辑内容。
3. **运行详情控制与下钻**：
   - 状态为 `RUNNING` / `PENDING` 时显示 **「取消运行」** 按钮（带二次确认，调用 `POST /api/v1/workflow-runs/{id}/cancel`）。
   - 状态为 `FAILED` / `CANCELLED` / `TIMED_OUT` / `BUDGET_EXCEEDED` 时显示 **「断点续跑」** 按钮（调用 `POST /api/v1/workflow-runs/{id}/resume`）。
   - 节点执行清单展示每个节点的 `nodeId`、节点类型（`AGENT` / `TOOL` / `GATE` / `PARALLEL`）、状态、尝试次数、耗时、Token 消耗；点击节点可展开结构化输出 JSON（支持一键复制）；若存在 `childRunId`，提供直达 `/operations?runId=...` 和 `/audit?runId=...` 的跳转链接。
   - 支持按 `status` 和 `workflowName` 筛选运行列表。

### F2 · Agent 评测中心（新增路由 `/evals` + 2 个轻量后端只读接口）

新增 **`EvalPage.vue`**（侧边栏入口「评测中心」），覆盖评测闭环全过程：

1. **轻量后端只读接口补齐（仅限 `EvalApiController` + `EvalEngine` + `EvalRunStore`）**：
   - `GET /api/v1/eval/datasets/{datasetId}`：返回 `{ dataset, cases }`，复用 `requireDataset` 的 `(projectId, env)` 项目隔离校验，无权返回 `403`，不存在返回 `404`。
   - `GET /api/v1/eval/runs?datasetId=...&limit=50`：返回当前 `(projectId, env)` 作用域下按 `startedAt` 倒序排列的 `List<EvalRun>`，严格过滤无权项目，上限 `limit <= 200`。
   - *(不新增 Flyway 迁移表，直接复用 V31 既有 `qa_eval_datasets`、`qa_eval_cases`、`qa_eval_runs` 表。)*
2. **评测集（Datasets）管理区**：
   - 展示当前项目评测集列表（名称、版本、`taskType` 徽章、创建时间）。
   - 点击某评测集在右侧/抽屉展示全部题目明细（`caseKey`、`prompt`、`expectedSchema`、`requiredTools`、`forbiddenTools`、`expectedKeywords`、`rubricJson`、Token/耗时上限）。
   - **导入评测集抽屉**：支持两种方式（Tab 切换）：
     - **JSON 快速导入**：粘贴完整导入 JSON 或上传 `.json` 文件（内置“填充登录用例示例”按钮，降低新手上手门槛）。
     - **可视化表单构建**：填写名称、版本、`taskType`（4 枚举下拉），动态增删题目行。
3. **发起评测抽屉（`StartEvalDrawer`）**：
   - 选定评测集（必填）。
   - 选择被测目标类型：`AGENT` 或 `WORKFLOW`，目标名称自动从 `/api/v1/profiles` 或 `/api/v1/workflows` 加载下拉选项（同时允许手动输入）。
   - 选择**基线评测运行 `baselineEvalRunId`**（可选）：下拉列出该评测集的历史运行（展示 `evalRunId` + 时间 + 通过率 + 门禁状态），彻底告别手工抄写 ID。
   - 选择**裁判 Profile `judgeProfile`**（可选）：下拉列出可用 Agent（默认提示 `qa-judge`；留空时显式提示“仅跑确定性打分，LLM 裁判将跳过，零额外裁判费用”）。
   - 可选 `maxTotalTokens` 总预算保护。
   - 提交调用 `POST /api/v1/eval/runs`（带明确 Loading 进度提示与防重复提交锁定）。
4. **评测运行与回归门禁结果面板**：
   - **门禁裁决横幅**：醒目展示 `GATE_PASSED`（通过）或 `GATE_FAILED`（阻断），失败时将 `gateReasons` 翻译为可读中文提示（如“存在禁用工具调用违规”、“通过率较基线下降超过 3%”、“平均 Token 消耗较基线上升超过 30%”）。
   - **4 项核心 KPI 卡片**：通过率（`passedCases / totalCases` + 较基线 `Δ%`）、综合平均分、平均 Token（+ 较基线 `Δ%`）、禁调工具违规次数。
   - **逐题明细表**：列出 `caseKey`、通过状态、确定性分、裁判状态（`SCORED`/`SKIPPED`/`JUDGE_ERROR`）与裁判分、Schema 合规、必调工具命中、禁调违规、Token、耗时；展开单行可查看完整失败原因、`judgeDetailsJson`（逐条 `criteria` 得分与 `deductions` 扣分项）及跳转 `childRunId` 审计轨迹。

### F3 · 测开领域知识库工作台（增强 `/knowledge`）

在现有 [KnowledgePage.vue](file:///d:/idea/sableos/qualityos-web/src/main/frontend/src/pages/KnowledgePage.vue) 顶部增加双模式 Tab，做到“测开专用优先、通用库无损兼容”：

1. **Tab 1：`测开领域知识库 (QA RAG)`**（对接 `/api/v1/knowledge/*`）：
   - **文档清单与多维筛选**：按 `QaDocType`（`PRD_MARKDOWN`、`OPENAPI_SPEC`、`SQL_DDL`、`DEFECT_HISTORY`、`CODE_SUMMARY`、`GENERIC`）、`version`、`sourceKey` 实时过滤；表格展示文档类型徽章、`sourceKey`、版本、标签胶囊、切片数、更新时间与删除操作（带确认弹窗）。
   - **单条 / 批量文档导入抽屉**：支持填写元信息或直接拖拽 `.md` / `.yaml` / `.yml` / `.json` / `.sql` 文件自动填充正文并推断默认 `docType`（如 `.sql` → `SQL_DDL`，`openapi*.yaml` → `OPENAPI_SPEC`）；调用 `POST /api/v1/knowledge/documents`。
   - **混合检索在线调试台**：输入自然语言或错误码查询（如 `ERR_AUTH_4012`），可选过滤 `docType` / `version` / `tag` / `topK`；调用 `POST /api/v1/knowledge/search`，直观呈现命中片段、融合相关性分值条、`sourceKey` 位置、命中标签，以及若发生降级（无向量模型降级词法检索）时的清晰说明提示。
2. **Tab 2：`通用知识库 (Legacy / Generic)`**：完整保留现有 `/api/v1/knowledge-bases` 的全部功能（建库、上传、代次、重建索引、检索），保证已有用法零破坏。

### F4 · 异步运行、Webhook 投递与测试证据面板（增强 `/operations` & `/sessions`）

1. **`/operations` 三标签页整合**：
   - **Tab 1：`运行详情`**（保留现有单次运行追踪与中断诊断）。
   - **Tab 2：`Webhook 投递`**（对接 `GET /api/v1/webhooks/deliveries` 与 `POST /api/v1/webhooks/deliveries/{deliveryId}/replay`）：
     - 按 `runId` / `status` 筛选投递列表（展示 `deliveryId`、`runId`、目标 URL、投递状态、HTTP 状态码、重试次数、最后投递时间）。
     - 展开单条可查看固化 JSON 载荷（含实时聚合的 `usage.promptTokens` / `completionTokens` 与 `evidenceSummary`）及失败原因；提供 **「重放投递」** 按钮（带确认弹窗）。
   - **Tab 3：`测试证据归档`**（对接 `GET /api/v1/evidence`、`GET /api/v1/evidence/{evidenceId}/content`、`POST /api/v1/evidence`）：
     - 按 `runId` / `evidenceType` 筛选证据列表，展示 `evidenceType`、文件名、大小、`sha256` 校验摘要（可复制）、关联 `runId`。
     - 图片类证据（`image/*`）支持弹窗大图灯箱预览；文本/JSON/日志类证据支持抽屉内嵌只读预览；所有类型均提供原文件下载按钮；支持手工上传补充证据文件。
2. **`/sessions` 测开调试增强**：
   - 发送栏提供轻量 **「结构化输出 Schema」** 下拉（默认“自由文本”，可选 5 套内置 QA Schema：`qa.test_plan.v1`、`qa.test_cases.v1`、`qa.failure_triage.v1`、`qa.quality_gate.v1`、`eval.judge_score.v1`）。
   - 当会话或运行返回合规 JSON / `structuredOutput` 时，消息卡片支持 **「格式化 JSON / 原始视图」** 切换与一键复制。
   - 提供 **「提交为异步长任务」** 快捷入口（针对长耗时生成任务，提交至 `POST /api/v1/runs/async` 并自动带上随机/自定义 `Idempotency-Key`，跳转或追踪进度）。

### F5 · MCP 自定义头与测开域视图增强（增强 `/tools`）

- 在 `/tools` 的 MCP 服务卡片中新增展示：
  - 作用域标签（`SHARED (*/*)` 或指定 `projectId / env`）；
  - 自定义请求头键名清单（如 `X-MCP-Readonly`、`X-MCP-Toolsets`；凡 `env:`/`config:` 凭据引用或敏感值一律以 `••••` 掩码，绝不暴露明文）；
  - 工具清单按 14 大测开域前缀（`case.`、`design.`、`git.`、`ui.`、`api.`、`data.`、`precision.`、`perf.`、`chaos.`、`sec.`、`obs.`、`metrics.`、`env.`、`report.`）自动渲染域分类徽章，便于一眼核对接入规范。

---

## 4. 数据与接口契约补充清单

| 接口 | 方法 | 说明 | 所属状态 |
| --- | --- | --- | --- |
| `/api/v1/eval/datasets/{datasetId}` | `GET` | 查询评测集元信息与全部题目 `cases`（项目隔离） | **本 PRD 新增（后端轻量补齐）** |
| `/api/v1/eval/runs` | `GET` | 列出当前 `(projectId, env)` 评测运行历史（支持 `datasetId`、`limit`） | **本 PRD 新增（后端轻量补齐）** |
| `/api/v1/workflows/**` & `/api/v1/workflow-runs/**` | `GET/POST` | 全部 7 个端点已就绪，前端补齐写入封装 `api/workflows.ts` | 后端已有 |
| `/api/v1/eval/**` | `GET/POST` | 导入、列表、启动、详情已就绪，前端新增 `api/evals.ts` | 后端已有 |
| `/api/v1/knowledge/**` | `GET/POST/DELETE` | 测开文档与检索 4 端点已就绪，前端新增 `api/qaKnowledge.ts` | 后端已有 |
| `/api/v1/webhooks/deliveries/**` & `/api/v1/evidence/**` | `GET/POST` | 投递查询/重放与证据列表/下载/上传已就绪，前端新增 `api/webhooks.ts` & `api/evidence.ts` | 后端已有 |

> **安全硬红线**：
> 1. 所有前端请求必须统一通过 `api/client.ts` 携带 `Authorization: Bearer ...`、`X-QualityOS-Project`、`X-QualityOS-Env` 请求头，切换全局项目/环境时自动刷新当前页面数据。
> 2. 后端新增的 2 个评测只读端点必须严格经过 `AccessAuthorizer.requireAuthenticated` 与 `DefaultAccessAuthorizer.matchesProjectScope` 校验，禁止跨项目越权读取。
> 3. 任何前端表单错误、401/403 鉴权失败、400 校验失败必须有明确可读的错误恢复提示，不得吞错或白屏。

---

## 5. Harness 验收标准（全部通过方可视为完成）

### 5.1 专属功能验收用例（`TC-Q10-01` ~ `TC-Q10-08`）

| 编号 | 验收场景 | 验证方式与通过判据 |
| --- | --- | --- |
| **TC-Q10-01** | 新增后端 `GET /api/v1/eval/runs` 与 `GET /api/v1/eval/datasets/{id}` 正常返回与越权拒绝 | JUnit 5 `MockMvc` 测试：同项目返回 `200` 且按时间倒序含完整 `cases`；跨项目返回 `403`；未认证返回 `401`；不存在返回 `404` |
| **TC-Q10-02** | 工作流页面启动、轮询、取消、断点续跑与 YAML 注册 | 前端 `api/workflows.ts` 单元测试 + 组件/集成验证：启动请求正确携带 `vars`/`async`；非法 YAML 展示内联错误；取消与续跑按钮按状态机严格显隐 |
| **TC-Q10-03** | 评测中心导入评测集、选择基线与裁判启动评测、门禁展示 | 验证 `EvalPage` 能正确渲染 `GATE_PASSED` / `GATE_FAILED` 与 3 类回归原因翻译、基线 `Δ` 计算、逐题裁判 `criteria` 展开与 `SKIPPED` 状态提示 |
| **TC-Q10-04** | 测开领域知识库导入、筛选、删除与混合检索 | 验证 `KnowledgePage` 双 Tab 切换互不干扰；`QaDocType` 筛选、`sourceKey` 检索与降级提示正确渲染；通用知识库既有功能零回归 |
| **TC-Q10-05** | Webhook 投递列表查看与重放、测试证据预览与下载 | 验证 `/operations` 三 Tab 切换；重放按钮带二次确认并刷新状态；图片证据可安全预览、SHA-256 可复制 |
| **TC-Q10-06** | 会话页结构化 Schema 选择与 JSON 格式化切换 | 验证选定 `qa.test_cases.v1` 后请求体正确附带 `outputSchema`；结构化输出可切换美化 JSON 与一键复制 |
| **TC-Q10-07** | 全局 `(projectId, env)` 切换联动刷新 | 切换项目/环境后，工作流、评测、测开知识库、Webhook、证据页均重新拉取对应作用域数据且不残留旧项目列表 |
| **TC-Q10-08** | 零静态构建产物漂移与离线可用性 | `npm ci && npm run test && npm run build` 0 错，静态产物更新至 `qualityos-web/src/main/resources/static/admin/**`，打包 Fat JAR 后访问 `/admin/evals`、`/admin/workflows`、`/admin/knowledge` 刷新不 404 |

### 5.2 全局统一 Harness 门禁（H1–H5）

- **H1 · 静态与类型门禁**：前端 `vue-tsc --noEmit` 0 错误；后端 `mvn -B spotless:check` + Spotless / Checkstyle / PMD / SpotBugs / ArchUnit 全绿。
- **H2 · 自动化测试**：前端 `npm run test` 全绿；后端 `mvn -B clean verify` 全绿（XML 口径 Failures = 0、Errors = 0），覆盖 `TC-Q10-01` 全正向与负向路径。
- **H3 · 前端构建入库**：执行 `npm ci && npm run build` 将产物同步入 `qualityos-web/src/main/resources/static/admin/**`。
- **H4 · 运行时红线**：新增后端接口严格遵循五字段响应信封、CRLF 日志净化、fail-closed 鉴权与项目隔离。
- **H5 · 验收留证**：产出 `specs/075-vue-qa-console-features/acceptance-report.md` 并同步更新总索引表。

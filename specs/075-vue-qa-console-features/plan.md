# Implementation Plan: Vue 3 测开调试控制台全功能补齐（Q10）

**Branch**: `075-vue-qa-console-features` | **Date**: 2027-01-02 | **Spec**: [spec.md](./spec.md)  
**Input**: Feature specification from `specs/075-vue-qa-console-features/spec.md` and `docs/requirements/qualityos/Q10-vue-qa-console-features.md`

---

## Summary

在零新增 Flyway 数据库迁移的前提下，分两条并行小线交付 Q10：
1. **后端极轻量只读补齐（`qualityos-core` / `qualityos-storage` / `qualityos-eval` / `qualityos-web`）**：为评测引擎补齐 `GET /api/v1/eval/datasets/{datasetId}`（含题目列表 `cases`）与 `GET /api/v1/eval/runs`（按 `(projectId, env)` 与可选 `datasetId` 倒序分页），严格复用既有 `AccessAuthorizer` 与 `DefaultAccessAuthorizer.matchesProjectScope` 项目隔离防线。
2. **前端 Vue 3 调试控制台功能补齐（`qualityos-web/src/main/frontend/`）**：升级 `WorkflowsPage.vue` 为全生命周期操作台；新增 `EvalPage.vue` 评测与回归门禁中心；增强 `KnowledgePage.vue`（测开领域知识库双 Tab）、`OperationsPage.vue`（运行/Webhook/测试证据三 Tab）、`SessionsPage.vue`（Schema 选择与 JSON 视图 + 异步提交）与 `ToolsPage.vue`（MCP 自定义头脱敏摘要与 14 域分类徽章），最后重建入库 `qualityos-web/src/main/resources/static/admin/**`。

---

## Technical Context

**Backend Language/Version**: Java 21, Spring Boot 3.5.16  
**Frontend Stack**: Vue 3.5.13, Vue Router 4.5.0, TypeScript 5.7.2, Vite 6.0.5（零外部 CDN、零重型第三方 UI 库）  
**Storage**: SQLite（默认）/ PostgreSQL 双轨，复用 Flyway V27–V31 既有表（**无新迁移**）  
**Testing**: 后端 JUnit 5 + Spring MockMvc (`mvn -B clean verify`)；前端 Node 原生测试 (`npm run test`) + TypeScript 严格检查 (`vue-tsc --noEmit`) + Vite 构建 (`npm run build`)  
**Target Platform**: 单 Fat JAR (`qualityos-boot-0.2.0.jar`) 内嵌 `/admin/**` 静态资源  
**Constraints**: 保持 HTTP 五字段响应信封恒定；用户输入进日志字面量 `replaceAll("[\r\n]", "_")` 净化；严禁 `synchronized` 包裹阻塞 JDBC；前端所有请求统一走 `api/client.ts` 携带 `Authorization` / `X-QualityOS-Project` / `X-QualityOS-Env`；前端修改必须 `npm ci && npm run build` 产出入库。

---

## Constitution Check

*GATE: Checked against `.specify/memory/constitution.md` (v1.0.1) & `AGENTS.md` hard constraints.*

| 原则 / 门禁 | 核对结果 | 说明 |
| --- | --- | --- |
| **I. JDK 21 + Spring Boot 3.x 单体** | PASS | 无新模块、无外部中间件、单 Fat JAR 交付 |
| **II & III. 自实现 ReAct + 禁用 Spring AI 自动 Tool** | PASS | 本特性不触碰 `ReActLoop` 或 `ProviderService` |
| **IV & V. Provider 显式映射 + Tool 单模块** | PASS | 不改动 Provider 映射与 `qualityos-tool` 模块划分 |
| **VI. 审计落库与依赖倒置** | PASS | 评测端口扩展仍在 `qualityos-core/eval/`，实现仍在 `storage` / `eval` / `web`，`core` 零反向依赖 |
| **VII. 沙箱与安全 fail-closed** | PASS | 2 个新增评测 GET 端点均过 `AccessAuthorizer` + `matchesProjectScope` + `limit` 上限收敛；MCP 头敏感值前端强制掩码 |
| **IX. 独立可演示与全量门禁** | PASS | 每个 User Story 均可独立在 `/admin/` 演示并通过 `npm run test` + `mvn -B clean verify` |

*Post-design re-check*: 无任何宪章偏离。

---

## Project Structure

### Documentation (this feature)

```text
specs/075-vue-qa-console-features/
├── spec.md
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── checklists/
│   └── requirements.md
├── contracts/
│   └── vue-qa-console-contract.md
└── tasks.md
```

### Source Code (affected paths)

```text
qualityos-core/src/main/java/com/qualityos/core/eval/
├── EvalEngine.java                  # 新增 listCases(datasetId) 与 listRuns(projectId, env, datasetId, limit)
└── EvalRunStore.java                # 新增 listRuns(projectId, env, datasetId, limit)

qualityos-storage/src/main/java/com/qualityos/storage/eval/
└── JpaEvalStore.java                # 实现 listRuns 按 started_at DESC 分页查询（无新表迁移）

qualityos-eval/src/main/java/com/qualityos/eval/
└── QaEvalEngineImpl.java            # 委托实现 listCases 与 listRuns

qualityos-web/src/main/java/com/qualityos/web/api/
└── EvalApiController.java           # 新增 GET /api/v1/eval/datasets/{datasetId} 与 GET /api/v1/eval/runs

qualityos-web/src/test/java/com/qualityos/web/api/
└── EvalApiQuerySecurityTest.java    # TC-Q10-01 正向 + 401/403/404 负向 MockMvc 测试

qualityos-web/src/main/frontend/
├── src/api/
│   ├── workflows.ts                 # 扩展 startWorkflow / cancelWorkflowRun / resumeWorkflowRun / registerWorkflow
│   ├── evals.ts                     # 新增：评测集导入/列表/详情、发起评测、运行列表/详情
│   ├── qaKnowledge.ts               # 新增：测开领域文档导入/列表/删除与混合检索
│   ├── webhooks.ts                  # 新增：Webhook 投递列表与重放
│   ├── evidence.ts                  # 新增：测试证据列表、预览 URL/Blob 获取与上传
│   └── endpoints.ts                 # 扩展 sessions/runs 异步与 outputSchema 参数支持
├── src/router/index.ts              # 新增 /evals 路由
├── src/components/
│   ├── AdminLayout.vue              # 导航注册「评测中心」入口
│   ├── WorkflowStartDrawer.vue      # 新增：启动工作流抽屉
│   ├── WorkflowRegisterDrawer.vue   # 新增：注册/编辑自定义工作流 YAML 抽屉
│   ├── EvalImportDrawer.vue         # 新增：评测集 JSON/表单导入抽屉
│   ├── EvalStartDrawer.vue          # 新增：发起评测（基线+裁判选择）抽屉
│   └── EvidencePreviewModal.vue     # 新增：图片灯箱与文本证据预览弹窗
├── src/pages/
│   ├── WorkflowsPage.vue            # 升级为可启动/取消/续跑/注册的交互控制台
│   ├── EvalPage.vue                 # 新增：评测中心与回归门禁看板
│   ├── KnowledgePage.vue            # 升级双 Tab（测开领域 RAG + 通用知识库）
│   ├── OperationsPage.vue           # 升级三 Tab（运行详情 + Webhook 投递 + 测试证据）
│   ├── SessionsPage.vue             # 增加 QA Schema 选择器、JSON 格式化切换与异步提交
│   └── ToolsPage.vue                # 展示 MCP 自定义头键名（脱敏）与 14 测开域徽章
├── src/utils/
│   ├── qaConsole.ts                 # 新增：门禁原因中文映射、MCP 14 域识别、头脱敏、工作流预设变量
│   └── ...
└── scripts/
    └── qa-console.test.mjs          # 前端核心逻辑单元测试（TC-Q10-02 ~ TC-Q10-06）

qualityos-web/src/main/resources/static/admin/   # npm run build 产物同步入库
```

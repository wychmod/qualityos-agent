# QualityOS（`qualityos-agent`）改造功能拆分与 PRD 总索引

> **全局架构蓝图**：见 [ARCHITECTURE-BLUEPRINT.md](./ARCHITECTURE-BLUEPRINT.md)（已纳入 `qualityos-design` / 原 `test-generator` 能力资产包定位与全栈路线图）。
>
> **本总索引是干什么的**：将原 `SableOS`（含上游 041–063 全量增强）改造为 **QualityOS 全栈测开体系的智能体引擎（`qualityos-agent`，以测试与质量保障为主业、兼容普通通用 Agent 并保留 Vue 调试控制台）** 的全部工作，拆分为 **12 份独立、串行有序、带强 Harness 验收门槛的 PRD（`Q01` – `Q12`）**（其中 `Q01`–`Q09` 为后端内核与测开业务闭环，`Q10`–`Q11` 为 Vue 3 调试控制台功能补齐与现代设计系统重构，`Q12` 为零依赖 CLI 分发与持续自更新体系）。每一份 PRD 必须通过其定义的 **H1–H5 Harness 全部验证项**，才能勾选完成并进入下一阶段。

---

## 1. 功能拆分总览与依赖关系

```mermaid
flowchart LR
    Q01["Q01 仓库瘦身与11模块更名 QualityOS (V24)"] --> Q02["Q02 双模式运行与项目环境隔离 (V25)"]
    Q02 --> Q03["Q03 结构化输出与 JSON Schema 强约束"]
    Q02 --> Q04["Q04 多模态消息与视觉附件 (V26)"]
    Q02 --> Q05["Q05 长耗时异步运行、Webhook 与证据归档 (V27)"]
    Q03 -.可选结构化字段.-> Q05
    Q02 --> Q06["Q06 容器执行沙箱与跨 Agent 委派 (V28)"]
    Q02 --> Q08["Q08 测开业务知识库增强 qualityos-knowledge (V29)"]

    Q03 --> Q07["Q07 确定性测开工作流引擎 qualityos-workflow (V30)"]
    Q04 --> Q07
    Q05 --> Q07
    Q06 --> Q07
    Q08 --> Q07

    Q03 --> Q09["Q09 Agent 评测引擎 qualityos-eval 与 MCP 接入规范 (V31)"]
    Q04 --> Q09
    Q07 --> Q09

    Q07 --> Q10["Q10 Vue 测开控制台全功能补齐"]
    Q08 --> Q10
    Q09 --> Q10
    Q10 --> Q11["Q11 Vue 控制台视觉重构 (DESIGN.md: Stripe + Linear + Warp)"]
    Q11 --> Q12["Q12 CLI 零依赖分发与持续自更新 (qos-agent upgrade)"]
```

| 序号 | PRD 文档 | 阶段 | 一句话定位 | 前置依赖 | Flyway 迁移 | Spec-Kit 包 | 状态 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **Q01** | [Q01-slim-and-rebrand.md](./Q01-slim-and-rebrand.md) | Phase 0 | 基于上游 063 批次清理原课程/冲突包袱，11 模块全线更名 `QualityOS`，保留 Vue 调试台、知识库与角色库 | 无 | **V24**（删冗余表） | [066](../../../specs/066-qualityos-slim-rebrand/) | `[x]` 已验收 |
| **Q02** | [Q02-dual-mode-and-project-isolation.md](./Q02-dual-mode-and-project-isolation.md) | Phase 1 | 建立 `qa / general` 双模式隔离与 `(projectId, env)` 多空间隔离 | Q01 | **V25** | [067](../../../specs/067-dual-mode-project-isolation/) | `[x]` 已验收 |
| **Q03** | [Q03-structured-output-contract.md](./Q03-structured-output-contract.md) | Phase 1 | 为 Provider 与 ReAct 补齐 JSON Schema 强约束结构化输出及自纠 | Q02 | 无（复用运行与审计表） | [068](../../../specs/068-structured-output-contract/) | `[x]` 已验收 |
| **Q04** | [Q04-multimodal-vision-runtime.md](./Q04-multimodal-vision-runtime.md) | Phase 1 | 支持图文多模态消息、工具截图附件、视觉能力门禁与 Vue 预览 | Q02 | **V26** | [069](../../../specs/069-multimodal-vision-runtime/) | `[x]` 已验收 |
| **Q05** | [Q05-async-long-run-and-webhook.md](./Q05-async-long-run-and-webhook.md) | Phase 1 | 解除 60s/10 轮限制，支持异步长任务、签名 Webhook 回调与证据永久归档 | Q02（可选 Q03） | **V27** | [070](../../../specs/070-async-long-run-webhook/) | `[x]` 已交付（[验收报告](../../../specs/070-async-long-run-webhook/acceptance-report.md)） |
| **Q06** | [Q06-container-sandbox-and-delegation.md](./Q06-container-sandbox-and-delegation.md) | Phase 1 | 为 Shell 工具补齐 Docker/K8s 容器执行沙箱，放开受控跨 Agent 委派 | Q02 | **V28** | [071](../../../specs/071-container-sandbox-delegation/) | `[x]` 已交付（[验收报告](../../../specs/071-container-sandbox-delegation/acceptance-report.md)） |
| **Q08** | [Q08-qa-knowledge-rag.md](./Q08-qa-knowledge-rag.md) | Phase 2 | 在既有 `qualityos-knowledge`（V23）基础上增强测开专属解析（OpenAPI/DDL/Diff/历史缺陷）与项目隔离 | Q02 | **V29** | [073](../../../specs/073-qa-knowledge-rag/) | `[x]` 已交付（[验收报告](../../../specs/073-qa-knowledge-rag/acceptance-report.md)） |
| **Q07** | [Q07-deterministic-qa-workflow.md](./Q07-deterministic-qa-workflow.md) | Phase 2 | 新增 `qualityos-workflow` 确定性 DAG/状态机编排与 6 条测开流水线（含纯 MCP 零克隆 `PR-CaseGen`） | Q03, Q04, Q05, Q06, Q08 | **V30** | [072](../../../specs/072-deterministic-qa-workflow/) | `[x]` 已交付（[验收报告](../../../specs/072-deterministic-qa-workflow/acceptance-report.md)） |
| **Q09** | [Q09-agent-eval-and-mcp-kit.md](./Q09-agent-eval-and-mcp-kit.md) | Phase 3–4 | 在既有 `evals/`（059）基础上扩展 `qualityos-eval` 退化门禁与 14 大测试域（含 `case`/`design`/`git`/`metrics`/`env`）MCP 契约自检器 | Q03, Q04, Q07 | **V31** | [074](../../../specs/074-qa-eval-mcp-kit/) | `[x]` 已交付（[验收报告](../../../specs/074-qa-eval-mcp-kit/acceptance-report.md)） |
| **Q10** | [Q10-vue-qa-console-features.md](./Q10-vue-qa-console-features.md) | Phase 4 | 将工作流交互、评测中心、测开领域知识库、异步 Webhook/证据及对话 Schema 补齐到 Vue 控制台（含 2 个轻量后端只读接口） | Q05, Q07, Q08, Q09 | 无（复用 V27–V31） | [075](../../../specs/075-vue-qa-console-features/) | `[x]` 已交付（[验收报告](../../../specs/075-vue-qa-console-features/acceptance-report.md)） |
| **Q11** | [Q11-vue-console-ui-redesign.md](./Q11-vue-console-ui-redesign.md) | Phase 4 | 深度 RE 现有暗黑单主题样式并落地全局 [DESIGN.md](../../../DESIGN.md)（Stripe + Linear + Warp 亮/暗双主题 Design Token 与交互体系） | Q10（可并行设计底座） | 无 | [076](../../../specs/076-vue-console-ui-redesign/) | `[x]` 已交付（[验收报告](../../../specs/076-vue-console-ui-redesign/acceptance-report.md)） |
| **Q12** | [Q12-cli-distribution-and-self-update.md](./Q12-cli-distribution-and-self-update.md) | Phase 4 | 标准本地 CLI 分发（`qos-agent`/`qos`）、Windows 无锁原子自更新（`upgrade`）、`doctor` 体检、`serve --open`、一键脚本/薄 npm 包与 GitHub Release 自动发版 | Q11 | 无 | [077](../../../specs/077-cli-distribution-and-self-update/) | `[x]` 已交付（[验收报告](../../../specs/077-cli-distribution-and-self-update/acceptance-report.md)） |

---

## 2. 全局统一 Harness 验证标准（每份 PRD 必须共同遵守）

在每一份 PRD 自身专属的业务验收用例（`TC-Qxx-*`）之外，以下 **5 层全局 Harness 门禁** 构成统一完成定义（DoD），**任意一项未通过均不得标记完成**：

| 门禁层 | 验证内容 | 权威执行命令 / 证据口径 |
| --- | --- | --- |
| **H1 · 静态与架构门禁** | Spotless 格式、阿里 P3C（PMD 6.55）、Checkstyle、SpotBugs + Find Security Bugs、ArchUnit 模块依赖方向 | `mvn -B spotless:check` + `mvn -B clean verify` 全绿；`*-core` 保持零反向依赖 |
| **H2 · 自动化单测与集成用例** | 该 PRD 定义的全部 `TC-Qxx-01..N` 必须落地为真实 JUnit 5 自动化用例（禁止只写手工步骤、禁止空断言、禁止靠 `Thread.sleep` 碰运气） | 统计口径以 `target/surefire-reports/TEST-*.xml` 及 Maven `Results: Tests run:` 为准，Failures = 0、Errors = 0 |
| **H3 · 数据库双轨迁移与前端构建** | 涉及新增 Flyway 迁移的 PRD 必须同时提供 `sqlite` 与 `postgresql` 双轨脚本并验证回放；涉及前端改动的必须重建静态产物 | `mvn -B clean verify` 覆盖 SQLite 迁移；前端执行 `npm ci && npm run build` 产出入库 |
| **H4 · 运行时硬红线核对** | ① JDK 21 虚拟线程内禁用 `synchronized` 包裹阻塞 I/O（改用 `ReentrantLock`）；② 容器唯一 `TaskDecorator` + `RuntimeContextSnapshot` 显式传播；③ 禁用 Spring AI 自动 Tool 执行；④ HTTP 五字段信封恒定；⑤ 用户输入进日志前字面量 CRLF 净化；⑥ 安全校验一律 fail-closed | 代码评审 + `ArchitectureTest` + 对应专项负向用例（401/403/400/DENIED） |
| **H5 · 验收留证与文档同步** | 在对应 feature 目录输出 `acceptance-report.md`（记录提交哈希、实跑测试数、每条 `TC-Qxx-*` 对应测试方法与结果、已知偏差），并同步勾选本索引表 | 未出 `acceptance-report.md` 或有核心 TC 缺失自动化覆盖的，一律视为**未完成** |

---

## 3. 推荐推进节奏

1. **先打通底座（Q01 → Q02）**：必须严格串行，先完成干净改名与双模/项目隔离。
2. **内核四件套可并行/分批（Q03 / Q04 / Q05 / Q06）**：均仅依赖 Q02，推荐优先级：**Q03（结构化输出）→ Q05（长异步与回调）→ Q04（多模态）→ Q06（容器沙箱与委派）**。
3. **测开业务大脑闭环（Q08 → Q07 → Q09）**：在已有 `qualityos-knowledge`（V23）与 `evals/`（059）之上做测开专属增强（Q08），落地多 Agent 确定性编排流水线（Q07），最后用评测门禁与 MCP 契约规范（Q09）把你陆续建设的 14 大测开能力域（含用例中台 `case.*`、测试设计 `design.*`、代码平台 `git.*`、精准 `precision.*`、压测 `perf.*`、度量 BI `metrics.*`、环境治理 `env.*`）全部串成闭环。
4. **全栈三层解耦与“看码/跑码双轨”定位**：
   - **三层分工**：**QualityOS Hub（用例/质量中台）**负责资产、目录树、人机评审与看板，并暴露 `case.*` MCP；**`qualityos-agent`（本仓库）**一核两用（个人桌边 CLI/Vue 调试 + 内网常驻 Workflow 服务）；**MCP 工具层**负责对接外部系统（GitHub 官方 MCP / CODING OpenAPI 薄封装 `git.*`、Playwright、接口、造数、观测等）。
   - **看代码 vs 跑代码双轨**：只读分析类（生成功能测试用例 `PR-CaseGen`、影响面评估、CI 失败归因）优先通过代码平台 MCP（`git.*`）零 Clone 直读 Diff/关联需求；需要编译执行与自愈的自动化脚本（`PR-TestGen`、`Auto-Heal`）走“MCP 定位 → 临时容器/Worktree 按需浅克隆跑测 → 跑绿提 MR”混合闭环。
5. **既有测开设计资产包协同（`qualityos-design`，原 `test-generator`）**：保留其独立仓库、26 宿主 `testcase-generator` Skill 与 WorkBuddy 技能市场包不动，作为 QualityOS L5-T1 能力供给方纳入体系——在 **Q03**（对齐 `qa.test_cases.v1` 字段）、**Q07**（消费 Phase 0～5 分角色 Prompt 与 `check_artifacts.py` 门禁，供 `qualityos-hub` 用例生产系统编排调用）与 **Q09**（复用确定性验收规则与质量权重做 `TEST_CASE_GEN` 评测）三个节点低侵入对接，不打乱 `Q01`–`Q09` 核心引擎推进节奏。
6. **独立官网与文档门户（收官外围项目 `qualityos-docs`）**：原仓库 `website/`、`design/` 已在 **Q01** 中彻底删除；待 QualityOS 引擎与测开子项目体系成型后，单独建仓（如 VitePress/Docusaurus）打造统一的 QualityOS 官网与全栈文档站，不与后端引擎仓耦合。

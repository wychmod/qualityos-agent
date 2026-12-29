# QualityOS 全栈测开体系架构与演进蓝图（v2.0 全景定稿）

> **核心架构决策（已全部确认）**
> 1. **品牌与命名**：全线统一 **`QualityOS`**（智能体引擎仓库为 `qualityos-agent`，包名 `com.qualityos.*`，配置前缀 `qualityos.*`，CLI 命令 `qos-agent`）。
> 2. **三层解耦 + 一核两用**：
>    - **质量控制面（`qualityos-hub`）**：System of Record —— 管需求与用例资产、人机评审、测试计划、统一报告与**质量/AI 效能度量 BI**，对外暴露 `case.*` / `metrics.*` MCP；
>    - **智能体引擎（`qualityos-agent`，本仓库）**：System of Action —— 一核两用（**个人桌边本地模式**通过 CLI/Vue 交互调试；**内网常驻服务模式**响应 Hub/CI 跑 Q07 确定性工作流），兼顾 `qa`（确定性优先、RAG 显式知识）与 `general`（普通通用助手）双模运行；
>    - **标准化 MCP 工具总线（14 大能力域）**：彻底解耦“思考大脑”与“外部手脚”。
> 3. **“看代码走 MCP、跑代码进容器”双轨原则**：
>    - **只读分析（功能用例生成 `PR-CaseGen`、影响面评估、CI 归因）**：通过 **GitHub 官方 MCP（只读模式）** 或 **CODING OpenAPI 薄封装 `git.*` MCP** 零本地 Clone 直读 Diff、关联需求与文件；
>    - **写测与自愈（`PR-TestGen`、`Auto-Heal`）**：走“MCP 定位 → 临时容器沙箱（Q06）/ Git Worktree 按需浅克隆跑测验证 → 跑绿经 `git.*` MCP 提 MR → 销毁临时空间”混合闭环。
> 4. **既有测开设计资产纳入（`qualityos-design`，原 `test-generator`）**：保持原仓库 26 宿主 Skill 与 WorkBuddy 技能市场包不动，作为 **L5-T1 官方能力资产供给方**，向 `qualityos-agent`、`qualityos-hub` 用例生产系统与 `qualityos-eval` 输出 Phase 0～5 分角色 Prompt、输出模板、质量权重与确定性验收脚本。
> 5. **确定性与 AI 边界铁律**：**算数字（度量/统计）、施压与熔断停压（压测）、故障注入与自动止损（混沌演练）、插桩与流量回放（精准）、跑全量回归套件** 100% 由确定性代码负责；**需求建模、用例与脚本生成、演练剧本规划与复盘、瓶颈诊断、失败归因、自然语言 BI 洞察、自愈修复**由 AI Agent 负责。

---

## 1. QualityOS 全线项目与子平台矩阵

| 层级 | 项目 / 平台名 | 核心定位 |
| --- | --- | --- |
| **核心智能体引擎（本仓库）** | **`qualityos-agent`** | QualityOS 的 Java 原生 AI Agent 运行时底座（一核两用：本机 CLI/Vue 调试 + 内网常驻 Workflow 服务；双模 `qa / general`）；Q01/Q02 已落地（Flyway V25），Q03–Q09 规格已定稿 |
| **质量控制面与度量中台** | **`qualityos-hub`** | 统一测开平台（独立前端 + 后端）：需求与**统一用例管理（TMS：手工功能用例 + 自动化用例 `@CaseId` 双向元数据绑定、Flaky 隔离、草稿箱评审）**、混排测试计划调度、质量门禁、统一报告与证据中心、**质量与 AI 效能度量 BI 驾驶舱**（对外暴露 `case.*` & `metrics.*` MCP） |
| **测试设计资产包（已有仓库）** | **`qualityos-design`**（原 `test-generator`） | **L5-T1 能力供给方**：保留既有 26 宿主 Skill 与技能市场包不动，向体系输出 Phase 0～5 分角色资产、质量权重与确定性解析/验收脚本（可封装 `design.*` MCP） |
| **精准测试平台** | **`qualityos-precision`** | **变更影响面与最小回归集引擎**：AST 静态调用链（Call Graph）+ 动态覆盖率采集（JaCoCo / Go cover / Istanbul）+ 线上真实流量录制回放 Diff；实现“改 1 行代码 → 精准定位受影响接口/存量用例 + 精准提示未覆盖高危变更去补测”（暴露 `precision.*` MCP） |
| **AI 智能压测平台** | **`qualityos-perf`** | **AI 建模 + 确定性施压熔断 + AI 瓶颈诊断**：基于线上流量/OpenAPI 自动生成混合配比压测脚本（k6 / JMeter / Locust），联动造数铺底；由确定性引擎施压并执行毫秒级硬熔断停压（绝不由 LLM 决策停压）；压后 AI 联查监控/慢 SQL/火焰图/GC/Trace 输出根因报告与基线对比（暴露 `perf.*` MCP） |
| **AI 评测平台** | **`qualityos-eval-platform`** | **Test-for-AI 独立评测平台**（基于引擎 Q09 `qualityos-eval` 内核向上扩展）：既评测测开 Agent 自身，也评测公司内部业务 LLM/RAG/Agent；提供黄金评测集版本管理、多模型/多 Prompt A/B 盲测横评、确定性指标 + LLM-as-a-Judge 裁判矩阵、幻觉与安全红队评测、基线趋势大盘与 CI 卡点 |
| **UI 自动化测试平台** | **`qualityos-ui`** | **Web / 移动端 / 小程序全栈 UI 自动化平台**：无障碍树优先（Playwright）+ Vision 视觉兜底（Canvas/小程序/非标控件）+ 分布式浏览器/真机池零 Token 并发回放（全量 Trace/录屏/HAR/截图入 Q05 永久证据）+ 视觉回归 Diff + 定位器自愈（只修定位器不改业务断言）+ Core Web Vitals 体验监测（暴露 `ui.*` MCP） |
| **混沌工程与故障演练平台（捣蛋演练）** | **`qualityos-chaos`** | **全链路韧性验证与红蓝演练（GameDay）平台**：基于 ChaosBlade / Chaos Mesh / JVM-Sandbox 实现基础设施、网络、中间件与应用方法级故障注入；内置爆炸半径硬限制、稳态假设校验与代码级秒级自动止损（绝不由 LLM 决定撤故障）；联动 AI 自动编排演练剧本、校验熔断/降级/告警并复盘反哺知识库（暴露 `chaos.*` MCP） |
| **其他测试专业能力子项目** | `qualityos-api` / `qualityos-data` / `qualityos-sec` / `qualityos-obs` / `qualityos-env` | 分别覆盖接口契约（含 OpenAPI Breaking Change）、造数与 Mock、安全合规、可观测与日志 RCA、测试环境治理与泳道管控；均可独立确定性运行并暴露标准 MCP |
| **标准化 MCP 生态** | `qualityos-mcp-*` | 统一遵循 Q09 **14 大标准能力域契约**（`case`, `design`, `git`, `ui`, `api`, `data`, `precision`, `perf`, `chaos`, `sec`, `obs`, `metrics`, `env`, `report`）；代码仓接入支持 **GitHub 官方 MCP（只读模式）** 与 **CODING OpenAPI 薄封装 `git.*` MCP** |
| **独立官网与文档门户** | **`qualityos-docs`** | QualityOS 全家桶统一官网与开发者文档站（VitePress / Docusaurus，Phase 5 独立建仓部署） |

---

## 2. QualityOS 全栈测开体系整体架构图（全景版）

```mermaid
flowchart TB
    subgraph L1["L1 · 触发与交互入口层"]
        direction LR
        HUBUI["QualityOS Hub 平台 Web (用例 / 计划 / 门禁 / BI 驾驶舱)"]
        EVALUI["AI 评测平台 Web (黄金集 / A/B 盲测 / 裁判大盘)"]
        AGENTUI["qualityos-agent 内置 Vue 控制台 (本机调试 / 审计 / 通用助手)"]
        CICD["CI/CD 流水线 (qos-agent run / workflow run / eval run)"]
        WH["外部事件 Webhook (Coding/GitHub MR / 线上告警 / 发布单)"]
        IM["IM 通知 (飞书 / 企微 / 钉钉 Webhook)"]
        DOCS["独立官网与文档门户 (qualityos-docs)"]
    end

    subgraph L2["L2 · QualityOS 质量控制面与度量中台 (确定性业务平台: qualityos-hub)"]
        direction LR
        TMS["统一用例管理 TMS (手工用例 + 自动化 @CaseId 双向绑定 / 草稿评审 / Flaky 隔离)"]
        PLAN["测试计划与调度中心 (排程 / 批次 / 并发控制)"]
        GATE["质量门禁引擎 (精准覆盖 / 功能 / 性能基线 / 安全 / AI Eval 红线)"]
        RPT["统一测试报告与证据中心 (Allure / Trace / 截图 / 火焰图)"]
        BI["质量与 AI 效能度量中心 (DORA / 逃逸率 / Flaky TopN / AI 用例采纳率 & Token ROI)"]
    end

    subgraph L3["L3 · QualityOS 智能体引擎层 (本仓库: qualityos-agent · 一核两用)"]
        direction TB
        MODE["双模式运行路由: QA 质量模式 (确定性优先 / RAG 显式知识) vs 通用助手模式"]
        WF["确定性工作流引擎 qualityos-workflow (6 条内置模板: PR-CaseGen零克隆 / PR-TestGen / UI-Explore-Gen / CI-Failure-Triage / Auto-Heal / Release-Risk-Gate)"]
        subgraph KERNEL["Agent 运行时内核"]
            direction LR
            REACT["ReAct 引擎 + JSON Schema 强约束 (Q03)"]
            MM["多模态 Vision 路由 + 故障恢复 (Q04)"]
            BUDGET["上下文预算 + 大日志引用 + 异步长任务/Webhook (Q05)"]
            GUARD["项目/环境隔离 (Q02) + Sandbox + 跨 Agent 委派 (Q06)"]
            AUDIT["全链路审计 (llm_calls / tool_invocations / traceId)"]
        end
        subgraph BRAIN["知识、记忆与评测内核"]
            direction LR
            RAG["测开知识库 qualityos-knowledge (PRD / OpenAPI / DDL / Diff / 历史缺陷)"]
            MEM["轻量记忆 (仅通用模式显式开启, QA 模式默认关闭)"]
            EVALK["评测内核 qualityos-eval (确定性审计打分 + LLM-as-a-Judge + CI 门禁)"]
        end
        MODE --> WF --> KERNEL
        KERNEL <--> BRAIN
    end

    subgraph L4["L4 · MCP 标准化协议总线 (14 大标准能力域 + 统一鉴权/沙箱/契约校验)"]
        direction LR
        MCPBUS["MCP Protocol (Streamable HTTP / stdio): case.* | design.* | git.* | ui.* | api.* | data.* | precision.* | perf.* | chaos.* | sec.* | obs.* | metrics.* | env.* | report.*"]
    end

    subgraph L5["L5 · 测开专业能力子平台矩阵 (确定性核心引擎 + 暴露标准 MCP)"]
        direction LR
        subgraph D1["左移设计与代码智能"]
            T1["1. 测试设计资产 (qualityos-design: 6角色 MBT / 26宿主 Skill)"]
            T2["2. 代码平台与白盒 (GitHub 官方 MCP / CODING 薄封装 git.* / 单测 / 静态扫描)"]
        end
        subgraph D2["精准测试与自动化执行"]
            T3["3. 精准测试平台 (qualityos-precision: AST 调用链 / 动态覆盖率 / 流量回放 Diff)"]
            T4["4. 接口与契约平台 (qualityos-api: HTTP/gRPC/OpenAPI Breaking Change)"]
            T5["5. UI 与端到端平台 (qualityos-ui: Playwright 无障碍树 + Vision + 真机云)"]
            T6["6. 造数工厂与 Mock (qualityos-data: 场景造数 / 脱敏 / 依赖 Stub)"]
        end
        subgraph D3["AI 压测、混沌与安全"]
            T7["7. AI 智能压测平台 (qualityos-perf: AI 流量建模 / 确定性施压与硬熔断 / AI 瓶颈归因)"]
            T8["8. 混沌工程平台 (qualityos-chaos: 故障注入 / 弱网 / 熔断降级验证)"]
            T9["9. 安全合规平台 (qualityos-sec: 越权 / 注入 / 依赖 CVE / 敏感扫描)"]
        end
        subgraph D4["右移观测、度量与 AI 评测"]
            T10["10. 线上观测与事故反哺 (qualityos-obs: 日志/Trace RCA -> 沉淀缺陷库 & 补回归用例)"]
            T11["11. AI 评测平台 (qualityos-eval-platform: 黄金集 / 多模型 A/B / 红队 / 质量门禁)"]
        end
    end

    subgraph L6["L6 · 环境治理、隔离执行与数据基础设施层"]
        direction LR
        ENV["测试环境治理与泳道 (qualityos-env: 环境锁 / MR 临时泳道 / 健康自检 env.*)"]
        K8S["容器级执行沙箱 (Docker / K8s Ephemeral Pod · 跑测按需浅克隆)"]
        WT["代码隔离工作区 (Git Worktree + 文件快照回滚)"]
        STORE["持久化存储 (PostgreSQL + SQLite 双轨 / 对象存储 S3 / MinIO / OLAP 度量数仓)"]
    end

    L1 --> L2
    L1 --> L3
    L2 <-->|"异步 Run/Workflow API + Webhook(Q05) + case.*/metrics.* MCP"| L3
    L3 --> L4
    L4 --> L5
    L2 -->|"确定性批量执行 (零 Token)"| L5
    L5 --> L6
    L3 -->|"容器跑测 / 自愈 / 证据归档"| L6
    T10 -.->|"线上事故反哺飞轮: 沉淀 DEFECT_HISTORY + 触发 PR-CaseGen"| BRAIN
```

---

## 3. 六大核心高阶子平台设计细化

### 3.1 精准测试平台（`qualityos-precision`）

- **解决什么痛点**：全量回归太慢太贵、不知道改了哪行代码会影响哪些核心业务、也不知道哪些高危代码变更根本没有被任何测试用例覆盖。
- **三层确定性能力 + AI 协同**：
  1. **静态代码影响面（AST Call Graph）**：解析 Git Diff 精确到变更类/方法，沿静态调用图向上追溯到受影响的 Controller API、MQ Consumer、定时任务与前端页面入口。
  2. **动态覆盖率与用例映射（JaCoCo / Go cover / Istanbul）**：在测试环境采集每条自动化/手工用例执行过的精确行号与分支，建立 **`方法/代码行 ↔ 用例 ID`** 双向映射库。
  3. **真实流量录制与回放 Diff**：录制线上脱敏请求，在新版本/泳道环境确定性重放并做字段级响应 Diff（自动忽略时间戳/TraceId 等噪声字段）。
  4. **与 `qualityos-agent` 联动（`precision.*` MCP）**：
     - `precision.analyze_diff_impact`：MR 提交时，1 秒算出“受影响的存量最小回归集”交由 `qualityos-hub` 零 Token 跑测；
     - `precision.find_uncovered_changes`：把**尚无用例覆盖的新增/高危分支代码**交给 `PR-CaseGen` / `PR-TestGen` 精准补用例，避免盲目生成垃圾用例。

### 3.2 AI 智能压测平台（`qualityos-perf`）

- **解决什么痛点**：写复杂多链路压测脚本耗时、压测数据难准备、压完只看到“P99 涨了”却找不到真正瓶颈在哪里。
- **三段式闭环（严守“AI 不碰停压开关”安全底线）**：
  1. **AI 场景建模与脚本生成**：读取网关监控流量占比 + OpenAPI + 业务链路，AI 自动生成混合业务配比、思考时间、参数化规则的 **k6 / JMeter / Locust** 脚本，并调用 `data.*` MCP 铺底压测数据。
  2. **确定性施压与秒级硬熔断**：由分布式发压机执行阶梯/浪涌/稳定性压测；**代码级红线守护**（禁止未授权目标/生产误打；错误率、RT、目标集群 CPU/连接池破红线由代码毫秒级自动中止施压）。
  3. **AI 性能瓶颈诊断与基线卡点（`perf.*` + `obs.*` MCP）**：压测结束后，Agent 自动拉取同窗口 Prometheus/Grafana 指标、慢 SQL、JVM GC 日志、CPU/内存火焰图与分布式 Trace，定位根因（DB 锁竞争 / 慢查询缺索引 / 线程池饥饿 / 缓存击穿 / Full GC），输出与历史基线对比的结构化报告，性能退化超阈值自动阻断发版。

### 3.3 质量与 AI 效能度量中心（`qualityos-hub` BI 子系统 + `metrics.*` MCP）

- **设计铁律**：**所有聚合指标由确定性 SQL / 物化视图计算（保证 100% 精确可审计）；AI 负责自然语言查数（ChatBI）、周期洞察报告与波动归因。**
- **两套核心指标大盘**：
  1. **研发与测试质量指标**：
     - 交付与稳定（DORA）：发布频率、变更失败率、平均恢复时长（MTTR）、线上故障逃逸率；
     - 测试资产健康度：需求/增量代码覆盖率（对接 `qualityos-precision`）、自动化通过率、**Flaky 不稳定用例 TopN 排行**、高频缺陷服务/模块热力图。
  2. **AI 测开效能与 ROI 指标（量化 QualityOS 自身价值）**：
     - 数据源直接对接 `qualityos-agent` 的 `llm_calls` / `tool_invocations` / `workflow_runs` / `eval_runs` 与 `qualityos-hub` 的草稿评审记录；
     - 核心指标：**AI 用例草稿采纳率**（原样通过 / 微调通过 / 驳回占比）、**AI 归因准确率与误报率**、**Auto-Heal 自愈成功率与估算节省人天**、**单次任务平均 Token 成本与多模型性价比曲线**。
- **AI 统计洞察（`metrics.*` MCP）**：暴露只读工具 `metrics.query_quality_kpi`、`metrics.get_flaky_topn`、`metrics.get_ai_roi`、`metrics.compare_release_trend`，支持负责人用自然语言直接追问并自动生成质量周报/月报与治理建议。

### 3.4 AI 评测平台（`qualityos-eval-platform`）

- **与引擎内 `qualityos-eval`（Q09）的关系**：
  - **`qualityos-eval`（本仓库 Q09 模块）**：轻量化、无头运行的评测执行内核 + `qos-agent eval run` CI 阻断命令行 + 基础评测 API；
  - **`qualityos-eval-platform`（独立扩展平台）**：面向全团队的可视化评测管理与治理平台，不仅评测 QualityOS 自己的测开 Agent，也能横向承接公司其他业务 AI 应用（客服 Agent、RAG 问答、代码助手）的评测：
    1. **黄金评测集与场景库**：按业务域版本化管理标准题库、线上坏案例（Bad Case）一键回流转评测样本；
    2. **多模型 / 多 Prompt / 多 RAG 策略 A/B 横评**：同一评测集一键并发对比不同模型/参数/Prompt，展示得分、延迟 P95、单题成本三维雷达图；
    3. **双层裁判体系**：确定性规则评分（JSON Schema、工具轨迹、代码可执行率、`qualityos-design` 验收规则）+ 可配置 Rubric 的 LLM-as-a-Judge + 人工抽检校准（检验裁判自身准确率）；
    4. **安全与鲁棒性红队评测**：Prompt 注入、越权调工具、跨项目知识套取、幻觉率专项测试集；
    5. **CI 回归门禁联动**：评测退化直接阻断 Prompt/Skill/模型版本上线。

### 3.5 UI 自动化测试平台（`qualityos-ui`）

- **解决什么痛点**：传统 UI 自动化“脚本难写、页面一改就全红、维护成本高到没人用、Canvas/小程序无 DOM 测不了、失败后很难分清是真 Bug 还是定位器漂移”。
- **确定性执行底座 + 多模态 AI 协同（严守“只修定位器、绝不篡改业务断言”铁律）**：
  1. **双端统一覆盖（Web + 移动端 / 小程序）**：
     - **Web 端**：以 **Playwright** 为核心，优先采用无障碍树（Accessibility Tree）与语义定位器（`getByRole` / `getByTestId`），告别脆弱绝对 XPath；
     - **移动端 / 小程序**：预留真机云与模拟器池（Appium / Airtest / ATX），针对无标准 DOM、Canvas 图表、富文本及非标弹窗通过 **Q04 Vision 多模态视觉理解**做坐标与状态兜底。
  2. **AI 探索建脚本 + 零 Token 分布式并发回放**：
     - 建脚本阶段：`qualityos-agent` 通过 `@playwright/mcp`（`ui.*` MCP）跑 `UI-Explore-Gen` 工作流，抓取页面无障碍树与截图，自动生成规范的 Page Object（POM）分层脚本；
     - 日常回归阶段：由 `qualityos-ui` 的 **Docker 浏览器池 / 真机池** 零 Token 确定性并发回放全量套件，自动采集 **Playwright Trace、执行录屏、Console 报错、Network HAR 与失败截图**，统一经 Q05 归档为 `PERMANENT` 测试证据。
  3. **多模态失败分诊与定位器受控自愈（Vision + `Auto-Heal`）**：
     - 用例失败时，Agent 同时读取 **失败截图（Q04 Vision）+ DOM 快照 + Console/Network 5xx 日志**，精准区分三类根因：① **页面渲染错乱/接口异常（真 Bug → 直接提缺陷草稿）**；② **环境/网络抖动（标记 Flaky）**；③ **仅前端按钮文案/DOM 结构微调（脚本漂移）**；
     - 仅当确认为脚本漂移时，在临时 Git Worktree 自动修补定位器并沙箱复跑验证（最多 2~3 轮，失败自动 025 回滚），跑绿后经 `git.*` MCP 提 MR 交测开评审——**硬约束禁止自愈节点放宽或删除业务断言**。
  4. **视觉回归（Visual Diff）与前端体验监测**：
     - 支持基准截图像素/区域比对（可配置忽略时间、价格、广告位等动态遮罩区），并由多模态模型辅助判定视觉差异是“预期改版”还是“样式错位/文字遮挡”；
     - 回放顺带采集 Core Web Vitals（LCP / CLS / 白屏时长）与静态资源 4xx/5xx，直接汇入 `qualityos-hub` 报告与度量中心。
  5. **标准 `ui.*` MCP 工具契约**：暴露 `ui.explore_page`、`ui.take_screenshot`（返回合规 `ImageContent` 接 Q04）、`ui.run_suite`、`ui.inspect_trace`、`ui.visual_diff`。

### 3.6 混沌工程与故障演练平台（`qualityos-chaos` / 捣蛋演练）

- **解决什么痛点**：平时功能/接口全绿，一到线上 Redis 抖动、下游超时、单节点宕机或弱网就直接雪崩，且不知道熔断、降级、重试幂等与监控告警是不是真的生效。
- **确定性注入与自动止损 + AI 剧本规划/复盘（严守“AI 不碰止损逃生开关”安全铁律）**：
  1. **三层故障注入矩阵（基于 ChaosBlade / Chaos Mesh / Toxiproxy / JVM-Sandbox）**：
     - **基础设施层**：CPU/内存打满、磁盘满/IO 慢、Pod Kill / 容器暂停、时钟偏移；
     - **网络与依赖层**：指定下游 RT 延迟、丢包、弱网、端口/域名断网、DNS 故障；
     - **应用与中间件层**：Java 方法级抛异常/超时注入（模拟支付/库存/风控下游 500）、DB 慢查询/连接池耗尽、Redis 缓存失效/雪崩、MQ 消费积压与重复消息投递。
  2. **稳态假设与爆炸半径硬护栏（100% 确定性代码守护）**：
     - **前置稳态检查**：演练前先确定性调用 `env.check_health` 确认基线健康，基线异常拒绝注入；
     - **爆炸半径封顶**：强制锁定目标 `(projectId, env)` / 单泳道 / 单 Pod 比例；生产环境默认锁死或强需双人审批 + 固定演练时间窗；
     - **秒级自动止损（Auto-Abort 逃生舱）**：实时监测核心 SLA 指标（错误率、P99、存活副本、核心业务成功率），破红线由代码**秒级自动撤销全部故障注入并恢复现场**，绝不依赖 LLM 临场判断是否撤故障。
  3. **AI 演练编排与 GameDay 复盘闭环（`chaos.*` + `obs.*` + `api.*`/`perf.*` MCP）**：
     - **AI 生成演练剧本**：Agent 结合 `precision.*`/`obs.*` 依赖拓扑与 Q08 历史线上事故，自动识别单点与弱依赖，输出结构化演练方案（注入目标、预期熔断/降级行为、RTO 目标、告警响应 SLA）；
     - **注入期自动化验韧性**：故障注入同时并发跑核心冒烟流量（联动 `qualityos-api` / `qualityos-perf`），自动验证熔断降级兜底、重试幂等（防重复扣款）以及监控告警是否按时触发；
     - **AI 复盘与反哺**：演练结束自动拉取 Trace、告警记录与错误日志，精准产出韧性隐患单（如“缺超时导致线程池打满”“告警漏报/延迟”），并沉淀进 Q08 知识库与常态化红蓝演练（GameDay）排期。
  4. **标准 `chaos.*` MCP 工具契约**：暴露 `chaos.list_scenarios`、`chaos.plan_experiment`、`chaos.run_experiment`（高危写操作，强受控与审批）、`chaos.abort_experiment`（一键应急恢复）、`chaos.get_experiment_report`。

### 3.7 `qualityos-hub` 统一用例模型（手工 + 自动化 `@CaseId` 双向绑定）

- **边界铁律**：Hub 统一管理**手工功能用例 + 自动化用例的元数据、关联映射、执行状态与治理开关**；代码级自动化脚本（单测 / 接口代码 / Playwright）源码仍留在 **Git 仓库**作为代码真源（配置/声明式接口用例可由 Hub/`qualityos-api` 在线编辑并导出 YAML 入 Git）。
- **核心数据关系**：
  - `test_case` 统一字段：`caseId`、所属模块、关联需求、`automationStatus`（`MANUAL_ONLY | AUTOMATED | QUARANTINED | DEPRECATED`）、自动化类型（`UNIT | API | UI | PERF`）；
  - `case_automation_bindings` 映射表：`caseId ↔ repo + filePath + testSymbol`、`lastRunStatus`、耗时与 `flakyScore`。
- **四大工程闭环**：
  1. **零手工同步**：自动化脚本统一标注 `@CaseId("TC-xxx")`（或 Playwright tag `@TC-xxx`），CI 上报 JUnit/Allure 结果后自动回写 Hub 刷新 `AUTOMATED` 状态、通过率、Flaky 榜单与 Q05 证据链接；
  2. **Flaky 一键隔离**：抖动用例在 Hub 切为 `QUARANTINED` 即可立刻移出阻断门禁并自动触发 `Auto-Heal` 工单，无需改代码发版；
  3. **混排测试计划**：同一发版计划自动将 `AUTOMATED` 用例派发给 `qualityos-api`/`qualityos-ui` 零 Token 并发跑、将 `MANUAL_ONLY` 分配给人工执行，汇总产出同一张质量门禁报告；
  4. **赋能 `case.*` MCP**：`case.search_cases` 返回完整 `automationStatus` 与绑定信息——`PR-CaseGen` 据此防重生成功能用例，`PR-TestGen`/`UI-Explore-Gen` 精准识别 `MANUAL_ONLY` 缺口补写脚本并自动带 `@CaseId` 回绑 Hub。

### 3.8 三项关键实战闭环补强

1. **测试环境治理与泳道管控（`qualityos-env` + `env.*` MCP）**：自动化/压测执行前先确定性调用 `env.check_health` 校验环境状态，提供环境占用锁与 MR 临时泳道隔离，避免把“环境挂了”误报成业务 Bug。
2. **生产故障 → 知识库 & 回归用例反哺飞轮**：线上 P0/P1 故障经 `obs.*` RCA 复盘后，自动将根因写入 Q08 `DEFECT_HISTORY` 知识库并触发 `PR-CaseGen` 生成防复发回归用例进入草稿箱，保证同类线上故障不再二次逃逸。
3. **双轨代码接入闭环**：
   - `PR-CaseGen`（功能用例）：`git.*` MCP（GitHub 官方只读 / CODING 薄封装）零 Clone 读 MR Diff + 关联需求 → `search_qa_knowledge` → `case.*` 查存量去重 → `qa.test_cases.v1` → `case.*` 写草稿箱；
   - `PR-TestGen`（自动化代码）：`precision.*` 找未覆盖变更 → 临时容器/Worktree 按需浅克隆写测 + 跑测 + `Auto-Heal` → 跑绿经 `git.*` MCP 提 MR。

---

## 4. `qualityos-agent` 本仓库改造全景与当前进度

> 截至 2026-12-28，**Q01（`066` 更名瘦身，V24）** 与 **Q02（`067` 双模运行与项目环境隔离，V25）** 已全部验收并推送至 `main`（全量门禁 2,464 项测试 0 失败）。

| 仓库模块现状 | 职责 |
| --- | --- |
| **既有 11 个模块（已更名 `qualityos-*`）** | `core`、`provider`、`memory`、`tool`、`channel-cli`、`web`（含保留的 Vue 3 调试台）、`storage`（SQLite/PG 双轨 V1–V25）、`cli`（`qos-agent`）、`boot`、`knowledge`（V23，待 Q08 V29 测开增强）、`persona` |
| **待新增 2 个核心模块** | `qualityos-workflow`（Q07 / V30，确定性 StateGraph 编排 + 6 条测开模板含零克隆 `PR-CaseGen`）、`qualityos-eval`（Q09 / V31，评测内核 + 14 域 MCP 契约自检） |

---

## 5. 全栈分阶段演进路线图

| 阶段 | 核心目标与交付物 | 关键里程碑 |
| --- | --- | --- |
| **Phase 0（✅ 已完成）** | **Q01 (`066`, V24)**：清理历史课程包袱、11 模块更名 `qualityos-*`、保留 Vue 调试台与知识库 | `mvn -B clean verify` 全绿 |
| **Phase 1（进行中：Q02 ✅ → Q03–Q06）** | **引擎内核补强**：双模与项目隔离（Q02 ✅）、JSON Schema 结构化输出（Q03）、多模态 Vision（Q04, V26）、异步长任务/Webhook/证据归档（Q05, V27）、Docker 容器沙箱与跨 Agent 委派（Q06, V28） | `qualityos-agent` 引擎内核全部就绪，可稳定对接 CI 与外部平台 |
| **Phase 2（Q08 → Q07 → Hub）** | 1. 引擎侧落地 **Q08（V29 测开知识库增强）** 与 **Q07（V30 确定性工作流，含零克隆 `PR-CaseGen` 与容器 `PR-TestGen`）**<br>2. 建设 **`qualityos-hub` v1**（用例生产/草稿评审 TMS + 计划/报告 + `case.*` MCP）并接入 GitHub 官方 / CODING 薄封装 `git.*` MCP 与 `qualityos-design` 资产 | 跑通「MR 触发零 Clone 生成功能用例进草稿箱人工评审 + CI 失败自动归因」生产闭环 |
| **Phase 3（UI 平台 + 接口 + 精准 + 数据环境）** | 1. 建设 **`qualityos-ui`（UI 自动化测试平台）**（Playwright 无障碍树 + Q04 Vision 兜底与视觉回归 + 浏览器池零 Token 并发回放 + 定位器自愈 + Core Web Vitals）<br>2. 建设 **`qualityos-api`**（接口契约 + OpenAPI Breaking Change）<br>3. 建设 **`qualityos-precision`（精准测试平台）**（AST 调用链 + 动态覆盖率 + 最小回归集 + 未覆盖变更补测）<br>4. 建设 **`qualityos-data`（造数/Mock）** 与 **`qualityos-env`（环境锁与健康自检）** | MR 变更实现“精准圈选最小回归集 + 缺口自动补测 + UI 多模态分诊与定位器自愈” |
| **Phase 4（AI 压测 + 捣蛋演练 + AI 度量 + AI 评测）** | 1. 落地引擎 **Q09（V31 `qualityos-eval` 内核 + 14 域 MCP 契约校验）**，并向上建设独立 **`qualityos-eval-platform`（AI 评测平台）**<br>2. 建设 **`qualityos-perf`（AI 智能压测平台）**（AI 建模 + 确定性施压硬熔断 + AI 瓶颈诊断）<br>3. 建设 **`qualityos-chaos`（混沌工程与捣蛋演练平台）**（三层故障注入 + 爆炸半径与秒级自动止损 + AI 剧本编排与 GameDay 复盘）<br>4. 在 `qualityos-hub` 上线 **质量与 AI 效能度量 BI 中心（`metrics.*` MCP + ChatBI 周报 + AI ROI 统计）**<br>5. 补齐 **`qualityos-sec`** 与线上事故反哺知识库/回归用例飞轮 | 建成覆盖功能、UI、精准、压测、捣蛋容灾演练、安全、度量、Test-for-AI 的完整 QualityOS 工程体系 |
| **Phase 5（独立官网与生态发布）** | 独立建仓 **`qualityos-docs`**（VitePress / Docusaurus）：发布 QualityOS 全景架构、各子平台文档、14 域 MCP 接入指南与实战案例 | 形成可对外开源/展示的完整测开技术体系门面 |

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
| **核心智能体引擎（本仓库）** | **`qualityos-agent`** | QualityOS 的 Java 原生 AI Agent 运行时底座（一核两用：本机 CLI/Vue 调试 + 内网常驻 Workflow 服务；双模 `qa / general`）；**Q01–Q09 全线已验收落地（13 模块、Flyway V31、2,739 项测试全绿）** |
| **质量控制面与度量中台** | **`qualityos-hub`** | 统一测开平台（独立前端 + 后端）：需求与**统一用例管理（TMS：手工功能用例 + 自动化用例 `@CaseId` 双向绑定、三层评审模板/清单、Flaky 隔离、草稿箱评审）**、版本与缺陷流、混排测试计划调度、质量门禁、**统一 MCP 治理台（目录/权限/待审批队列/调用审计）**、多渠道消息模板与飞书交互 Bot、**质量与 AI 效能度量 BI 驾驶舱**（对外暴露 `case.*` & `metrics.*` MCP） |
| **一体化浏览器测开伴侣扩展（已有资产融合）** | **`qualityos-chrome-extension`** | **合二为一的 Chrome 扩展入口**：融合 GitHub 已有「Chrome 抓取接口一键存为用例」工具 + UI 步骤录制扩展 + 持久化登录态（`chrome_profiles`）+ 页面对象注册表；测试人员逛一遍业务即可同时沉淀 **接口用例（同步入 `qualityos-api` / Hub）+ UI 录制脚本（交 AI 润色为 POM）** |
| **端侧三类轻量物理代理** | **`qualityos-edge-agents`**（`device-agent` / `perf-agent` / `ops-agent`） | 解决服务端够不到真机/内网测试机的痛点：`device-agent`（Android/iOS 真机 + `scrcpy` 投屏 + **`mitmweb` 手机代理抓包直转接口用例** + `cdp_bridge` 小程序/WebView 调试 + APK/IPA 库）、`perf-agent`（分布式施压机节点 + 结果汇总）、`ops-agent`（测试机主机/服务探针 + 日志取证 + 辅助自愈） |
| **统一文档、原型与 OCR 解析服务** | **`qualityos-doc-ocr`** | 面向国内测开高频输入底座：支持 **Axure 原型解析**、Tika 千种办公文档（PDF/Word/Excel/PPT）解析，以及 **PaddleOCR / Tesseract + 在线视觉大模型自动降级 + 文本纠错**，为需求评审、Q08 知识库与移动端文字识别供粮 |
| **测试设计资产包（已有仓库）** | **`qualityos-design`**（原 `test-generator`） | **L5-T1 能力供给方**：保留既有 26 宿主 Skill 与技能市场包不动，向体系输出 **AI 需求评审**（左移拦烂需求）与 Phase 0～5 分角色资产、质量权重及确定性解析/验收脚本（可封装 `design.*` MCP） |
| **精准测试 / 代码覆盖率平台** | **`qualityos-precision`** | **代码覆盖率与变更影响面系统**：聚焦全量覆盖率与 **增量代码覆盖率（基于 Git Diff 精确到行与分支）**，支持多语言插桩采集（JaCoCo / Go cover / coverage.py / Istanbul）、**`方法/代码行 ↔ 用例 ID` 双向映射**、AST 静态调用链反查最小回归集与覆盖率门禁，并把未覆盖的高危新增代码行精准推给 AI 补用例（暴露 `precision.*` MCP） |
| **AI 流量录制与回放平台** | **`qualityos-replay`** | **零依赖真实流量回归平台**：录制线上入口流量及全量子调用（DB / Redis / MQ / 下游 RPC 返回值 Mock），回放不污染测试库；结合 **AI 语义聚类去重**（百万流量筛出黄金集）、**AI 智能 Diff 降噪**（告别手写动态字段白名单）与流量逆向反演接口用例/契约/压测配比 |
| **AI 自主探索与录屏复现平台** | **`qualityos-explorer`** | **无脚本仿真用户群测 + 线上操作录屏复现**：派出多画像 AI 虚拟用户（小白/羊毛党/弱网/狂点提交）自主漫游抓死链/白屏/逻辑死胡同并输出最小复现脚本；同时将线上报错前 30 秒用户操作录屏（rrweb 脱敏）一键转 Playwright 复现用例 |
| **AI 智能压测平台** | **`qualityos-perf`** | **AI 建模 + 确定性施压熔断 + AI 瓶颈诊断**：基于线上流量/OpenAPI 自动生成混合配比压测脚本（k6 / JMeter / Locust），联动造数铺底；由确定性引擎施压并执行毫秒级硬熔断停压（绝不由 LLM 决策停压）；压后 AI 联查监控/慢 SQL/火焰图/GC/Trace 输出根因报告与基线对比（暴露 `perf.*` MCP） |
| **AI 评测与红队对抗平台** | **`qualityos-eval-platform`** | **Test-for-AI 独立评测与安全红队平台**（基于引擎 Q09 `qualityos-eval` 内核向上扩展）：既评测测开 Agent 自身，也评测公司内部业务 LLM/RAG/Agent；提供黄金集版本管理、多模型/多 Prompt A/B 盲测、双层裁判矩阵、**AI 红队对抗（Prompt 越狱/注入/RAG 投毒/越权调用）**与 CI 门禁 |
| **UI 自动化测试平台** | **`qualityos-ui`** | **Web / 移动端 / 小程序全栈 UI 自动化平台**：无障碍树优先（Playwright）+ Vision 视觉兜底（Canvas/小程序/非标控件）+ 分布式浏览器/真机池零 Token 并发回放（全量 Trace/录屏/HAR/截图入 Q05 永久证据）+ 视觉回归 Diff + 定位器自愈（只修定位器不改业务断言）+ Core Web Vitals 体验监测（暴露 `ui.*` MCP） |
| **混沌工程与故障演练平台（捣蛋演练）** | **`qualityos-chaos`** | **全链路韧性验证与红蓝演练（GameDay）平台**：基于 ChaosBlade / Chaos Mesh / JVM-Sandbox 实现基础设施、网络、中间件与应用方法级故障注入；内置爆炸半径硬限制、稳态假设校验与代码级秒级自动止损（绝不由 LLM 决定撤故障）；联动 AI 自动编排演练剧本、校验熔断/降级/告警并复盘反哺知识库（暴露 `chaos.*` MCP） |
| **造数工厂、挡板与时间穿越平台** | **`qualityos-data`** | **测试数据与服务虚拟化基础设施**：场景化一键造数编排、第三方服务虚拟化（支付/短信/风控挡板与异常注入）、数据脱敏与**时间穿越/时钟漂移工具**（测 7 天自动确认、跨月出账、活动秒杀等时间强依赖逻辑，暴露 `data.*` MCP） |
| **安全灰盒与业务合规测试平台** | **`qualityos-sec`** | **测开向安全与合规平台**：IAST 灰盒插桩（跑功能/接口顺带抓 SQL 注入/SSRF/敏感回显）、业务水平/垂直越权与并发防刷专项、开源依赖 SCA/CVE 门禁、隐私与敏感字段脱敏巡检（暴露 `sec.*` MCP） |
| **数据一致性与对账测试平台** | **`qualityos-recon`** | **跨库/异步/资金与数仓核对平台**：核对跨微服务最终一致性、订单/支付/账务资金对账、缓存与 DB 一致性、分库分表迁移及 ETL/数仓字段漂移校验；AI 辅助生成对账规则并定位资损根因（归入 `data.*` / `recon.*` MCP） |
| **线上拨测与灰度验收平台** | **`qualityos-canary`** | **主动右移巡检与发布验收平台**：核心交易黄金链路定时拨测（测试/影子账号）、发版灰度期基准组 vs 灰度组自动指标对比（Canary Analysis）与异常自动拦停回滚；失败自动交 `CI-Failure-Triage` 定性（归入 `obs.*` / `canary.*` MCP） |
| **其他测试专业能力子项目** | `qualityos-api`（含异步 MQ/定时任务）/ `qualityos-obs` / `qualityos-env` | 分别覆盖接口契约（HTTP/gRPC/OpenAPI Breaking Change + Kafka/RocketMQ/Job 异步测试）、可观测与日志 RCA、测试环境治理与泳道管控；均可独立确定性运行并暴露标准 MCP |
| **标准化 MCP 生态** | `qualityos-mcp-*` | 统一遵循 Q09 **14 大标准能力域契约**（`case`, `design`, `git`, `ui`, `api`, `data`, `precision`, `perf`, `chaos`, `sec`, `obs`, `metrics`, `env`, `report`）；代码仓接入支持 **GitHub 官方 MCP（只读模式）** 与 **CODING OpenAPI 薄封装 `git.*` MCP** |
| **独立官网与文档门户** | **`qualityos-docs`** | QualityOS 全家桶统一官网与开发者文档站（VitePress / Docusaurus，Phase 5 独立建仓部署） |

---

## 2. QualityOS 全栈测开体系整体架构图（全景版）

```mermaid
flowchart TB
    subgraph L1["L1 · 触发与交互入口层"]
        direction LR
        HUBUI["QualityOS Hub 平台 Web (用例 / 评审 / 缺陷 / MCP 治理台 / BI 驾驶舱)"]
        EVALUI["AI 评测平台 Web (黄金集 / A/B 盲测 / 裁判大盘)"]
        EXT["一体化 Chrome 测开扩展 (抓包存接口用例 + UI 录制 + 登录态复用)"]
        AGENTUI["qualityos-agent 内置 Vue 控制台 (本机调试 / 审计 / 通用助手)"]
        CICD["CI/CD 流水线 (qos-agent run / workflow run / eval run)"]
        WH["外部事件 Webhook (Coding/GitHub MR / 线上告警 / 发布单)"]
        IM["IM 通知与交互 Bot (飞书双向 Bot / 企微 / 钉钉模板路由)"]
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
            T1["1. 测试设计资产 (qualityos-design: AI 需求评审 / 6角色 MBT / 26宿主 Skill)"]
            T2["2. 代码平台与白盒 (GitHub/CODING git.* MCP / AI 变异测试防绿色幻觉 / 静态扫描)"]
        end
        subgraph D2["覆盖率、流量回放与自动化执行"]
            T3["3. 精准覆盖率平台 (qualityos-precision: 全量/增量 Git Diff 覆盖率 / 代码行↔用例映射 / AST 调用链)"]
            T4["4. AI 流量回放平台 (qualityos-replay: 子调用 Mock / AI 语义去重 / 智能 Diff 降噪)"]
            T5["5. 接口、契约与 Fuzz (qualityos-api: HTTP/gRPC/MQ/Pact 契约/DDL 仿真/LLM 智能 Fuzz)"]
            T6["6. UI 与自主探索平台 (qualityos-ui + qualityos-explorer: Playwright+Vision / 仿真用户漫游 / 线上录屏转脚本)"]
            T7["7. 造数工厂与 Mock (qualityos-data: 场景造数 / 挡板 / 时间穿越 / 50+ 百宝箱)"]
        end
        subgraph D3["AI 压测、混沌与安全"]
            T8["8. AI 智能压测平台 (qualityos-perf: AI 流量建模 / 确定性施压硬熔断 / AI 瓶颈归因)"]
            T9["9. 混沌捣蛋演练平台 (qualityos-chaos: 三层故障注入 / 爆炸半径与秒级止损 / GameDay 复盘)"]
            T10["10. 安全与数据对账 (qualityos-sec IAST+越权防刷 / qualityos-recon 跨库与资金对账)"]
        end
        subgraph D4["右移观测、灰度与 AI 评测红队"]
            T11["11. 线上拨测与观测反哺 (qualityos-canary 灰度验收 / qualityos-obs Trace RCA -> 沉淀缺陷库)"]
            T12["12. AI 评测与红队平台 (qualityos-eval-platform: 黄金集 / 多模型 A/B / AI 红队对抗 / 门禁)"]
        end
    end

    subgraph L6["L6 · 端侧代理、环境治理、隔离执行与数据基础设施层"]
        direction LR
        EDGE["端侧三代理 (device-agent 真机/抓包 / perf-agent 分布式压测机 / ops-agent 日志探针)"]
        ENV["测试环境治理与工具箱 (qualityos-env: 环境锁 / 泳道 / Text2SQL 查库 / 服务启停 / 快传 / 导航)"]
        DOCOCR["统一文档与 OCR 服务 (qualityos-doc-ocr: Axure 原型 / Tika / PaddleOCR + 视觉大模型降级)"]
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
    T11 -.->|"线上事故反哺飞轮: 沉淀 DEFECT_HISTORY + 触发 PR-CaseGen"| BRAIN
```

---

## 3. 核心专项子平台设计细化

### 3.1 精准测试 / 代码覆盖率平台（`qualityos-precision`）

- **定位边界（纯粹聚焦代码覆盖率系统）**：回答“**改了哪些代码、测试跑到了多少行/分支、哪些新增高危代码还没测、该跑哪几条存量用例**”（流量录制回放独立归属 `qualityos-replay`，不混杂于此）。
- **核心确定性能力 + AI 协同**：
  1. **全量 & 增量代码覆盖率（核心主业）**：支持 Java（JaCoCo 字节码插桩）、Go（go cover）、Python（coverage.py）、前端（Istanbul/V8）实时或离线采集；结合 Git Diff 精确计算本次 MR / 版本的**增量行覆盖率与增量分支覆盖率**，提供源码级红绿染色视图与发版红线门禁。
  2. **方法/代码行 ↔ 用例 ID 双向映射**：记录每条自动化与手工用例实际覆盖到的类、方法与代码行，沉淀精确映射关系。
  3. **AST 静态调用链（Call Graph）反查**：解析变更方法沿调用图向上追溯到受影响的 Controller API、MQ 消费者、定时任务与页面入口。
  4. **与 `qualityos-agent` 联动（`precision.*` MCP）**：
     - `precision.analyze_diff_impact`：MR 提交时秒级算出受影响的存量最小回归集交由 `qualityos-hub` 零 Token 跑测；
     - `precision.find_uncovered_changes`：把**增量覆盖率为 0 的新增/高危代码行**精准交给 `PR-CaseGen` / `PR-TestGen` 补用例，彻底消灭盲目生成。

### 3.1b AI 流量录制与回放平台（`qualityos-replay`）

- **解决什么痛点**：手工构造复杂线上参数太难、联调环境不稳定、大促或核心重构回归害怕遗漏隐性线上场景。
- **确定性子调用 Mock + AI 降噪与反演**：
  1. **全量入口 + 子调用录制与零依赖回放**：借鉴阿里 Doom / JVM-Sandbox-Repeater / Keploy 思路，录制线上 HTTP/RPC 入口请求的同时，将执行链路中的 **DB、Redis、MQ、下游 RPC 返回值原样录制为 Mock 桩**，回放新版本代码时零外部依赖、零污染测试库。
  2. **AI 语义聚类去重与黄金集筛选**：自动过滤心跳/重试/等价重复流量，从百万线上请求中按业务语义筛选出覆盖全部分支的几百条“黄金回归流量”。
  3. **AI 智能 Diff 降噪**：无需手写海量动态字段（`timestamp`、`traceId`、`uuid`、排序抖动）忽略正则，AI 结合业务语义自动判别字段差异是“动态噪声”还是“真回归 Bug”。
  4. **流量逆向反演资产**：将聚类后的真实业务流量反演生成 OpenAPI 契约、接口测试用例与压测配比模型。

### 3.1c AI 自主探索与线上录屏复现平台（`qualityos-explorer`）

- **解决什么痛点**：固定脚本只能测“想到的路径”，测不出意料之外的交互死胡同；线上偶发诡异 Bug 经常“开发本地复现不了”。
- **两大 AI 原生能力**：
  1. **多画像 AI 仿真虚拟用户自主探索**：不写死步骤，给目标与性格画像（如“手抖狂点提交的新客”“专薅券漏洞的羊毛党”“弱网切换用户”），由多模态 Agent（无障碍树 + Vision）自主漫游新版本 Web/App，自动抓死链、白屏、按钮失效、逻辑死循环与 Console/5xx 报错，收敛输出**最小复现步骤 + 录屏 + Playwright 脚本**；
  2. **线上用户操作录屏 → 自动生成复现用例**：前端轻量录屏（rrweb / Sentry Replay 机制）记录线上报错前 30 秒脱敏交互与网络请求，AI 一键翻译为可在测试环境直接运行的 Playwright 复现脚本与接口重放包。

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
    4. **AI 安全红队对抗评测（Red Teaming）**：借鉴 PyRIT / Promptfoo Red Team / Garak 思路，用攻击型 Red-Team Agent 自动多轮套话、编码绕过与角色诱导，专项压测内部 AI 应用与 Agent 的 **Prompt 越狱注入、系统提示词套取、RAG 知识投毒、工具越权调用与隐私泄露**，定期输出红队体检报告（联动 `qualityos-sec`）；
    5. **CI 回归门禁联动**：评测退化直接阻断 Prompt/Skill/模型版本上线。

### 3.5 UI 自动化测试平台（`qualityos-ui`）

- **解决什么痛点**：传统 UI 自动化“脚本难写、页面一改就全红、维护成本高到没人用、Canvas/小程序无 DOM 测不了、失败后很难分清是真 Bug 还是定位器漂移”。
- **确定性执行底座 + 多模态 AI 协同（严守“只修定位器、绝不篡改业务断言”铁律）**：
  1. **双端统一覆盖（Web + 移动端 / 小程序）**：
     - **Web 端**：以 **Playwright** 为核心，优先采用无障碍树（Accessibility Tree）与语义定位器（`getByRole` / `getByTestId`），告别脆弱绝对 XPath；
     - **移动端 / 小程序与云真机专项**：预留云真机与模拟器池（STF / Sonic / Appium / Airtest / ATX），支持 AI 智能 Monkey/Fastbot 崩溃遍历、客户端专项性能（FPS/卡顿/内存泄漏/耗电/冷启动/包体积门禁），以及针对无 DOM、Canvas 图表与非标弹窗的 **Q04 Vision 多模态视觉兜底**；
     - **国际化（i18n）与无障碍（A11y）专项插件**：多语言爆框/截断/漏翻/RTL 布局视觉自动巡检（Q04 Vision）+ WCAG 无障碍扫描（axe-core）。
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

### 3.8 其余四大核心专项与平台聚合边界（不盲目造空壳）

1. **数据一致性与对账测试平台（`qualityos-recon`）**：针对电商/金融/支付/微服务异步与数仓场景，通过确定性规则引擎与 SQL/流比对核验订单、账务、库存、缓存 vs DB、分库分表迁移及 ETL 字段漂移；AI 根据 DDL 与业务规则辅助生成对账规则并在发现资损/脏数据时反查上游变更。
2. **线上拨测与灰度验收平台（`qualityos-canary`）**：主动右移防线——定时使用测试/影子账号拨测黄金交易链路，发版切灰度时自动对比基准组 vs 灰度组错误率/RT/核心转化指标（Canary Analysis），异常自动阻断或触发回滚，并将失败 Trace + 截图交给 `CI-Failure-Triage` 快速定性。
3. **造数工厂 + 挡板虚拟化 + 时间穿越 + 测开百宝箱（`qualityos-data` 深化）**：除场景化一键造数、第三方服务虚拟化（Service Virtualization，可注入超时/验签失败/余额不足）与**时间穿越/时钟漂移工具**外，内置 **50+ 测开高频小工具**（JWT/编解码/加解密/正则/JSONPath/Crontab/随机中文数据）及 **可编程自定义变量函数 DSL + AI 辅助生成变量函数（`{{fn()}}` 全局供接口与 UI 用例引用）**。
4. **IAST 灰盒与业务安全平台（`qualityos-sec` 深化）**：重点覆盖 **IAST 插桩灰盒**（功能/接口自动化执行期间顺带捕获 SQL 注入、SSRF、敏感明文回显）、**水平/垂直越权与并发防刷专项**（防超卖/重复领券/重复扣款）、开源依赖 SCA/CVE 扫描及隐私脱敏合规巡检。
5. **前沿 AI 白盒/协议专项挂载与平台聚合边界（控制平台数量、不污染覆盖率平台）**：
   - **AI 变异测试（专治 AI 写代码的「绿色幻觉」）**：与 `qualityos-precision` 形成互补（覆盖率系统答“代码跑到没”，变异测试答“测试断言真能抓到 Bug 吗”）；LLM 仅对 MR 资损/风控核心路径定向注入高价值变异体（改 `>=` 为 `>`、删校验等），幸存变异体直接交给 `PR-TestGen` 补强断言 → 归入白盒质量门禁；
   - **LLM 引导智能模糊测试（Fuzzing）与业务不变量测试（Property-Based）**：语义 + 覆盖率双引导构造畸形/极端输入爆破深层分支，并由 AI 提炼业务不变量（如账户余额永不为负、总账恒守恒）跑万级随机操作序列找反例 → 并入 **`qualityos-api` / `qualityos-sec`**；
   - **消费者驱动契约（Pact / Protobuf / OpenAPI / MQ Schema）与数据库 DDL 影子库迁移仿真**（检锁表/索引失效/回滚脚本）+ 异步消息（Kafka/RocketMQ 造消息、幂等/乱序/死信）与定时任务触发断言 → 并入 **`qualityos-api`** 与 **`qualityos-hub` 发布门禁**；
   - 云真机（含 APK/IPA 安装包库）/ 客户端性能 / i18n / A11y → 并入 **`qualityos-ui`**；
   - 发布准入“变更三板斧”、版本规划、缺陷流、用例三层评审模板（整体/用例/步骤级）、通知模板路由与 **统一 MCP 治理台（目录/权限/待审批队列/调用审计）** → 并入 **`qualityos-hub`**。

### 3.9 端侧采集、零门槛录入与跨模块“资产一键转化”飞轮（吸收实战提效能力）

1. **一体化浏览器测开伴侣扩展（`qualityos-chrome-extension`）**：
   - 将 GitHub 已有 **「Chrome 抓取 HTTP 接口一键存为用例」** 工具与 **「UI 录制插件 + 持久化登录态（`chrome_profiles`）+ 页面对象注册表」** 融合为同一个 Chrome 扩展；
   - 测试同学日常点一遍业务页面即可“一鱼两吃”：后台抓到的接口流量自动过滤去噪、提取鉴权与变量并入库为 **接口测试用例**；前台交互步骤自动生成 **UI 录制流**，一键交由 `qualityos-agent` 润色为规范 POM 脚本。
2. **端侧三类轻量物理代理（`device-agent` / `perf-agent` / `ops-agent`）**：
   - **`device-agent`**：承载远程 Android/iOS 真机、`scrcpy` 投屏剪贴板、`cdp_bridge`（WebView/小程序调试）与 **`mitmweb` 手机代理抓包（移动端流量直转接口用例）**；
   - **`perf-agent`**：独立分布式施压机节点协议，支持多节点并发施压与实时结果合并；
   - **`ops-agent`**：测试机运维探针，负责主机概览、微服务状态巡检/启停、日志取证与辅助自愈。
3. **跨模块“资产一键转化与 AI 裂变”流水线**：
   - **左移第一关（AI 需求评审 + 文档/原型/OCR）**：先经 `qualityos-doc-ocr` 解析 **Axure 原型 / PDF / Word / 截图（PaddleOCR + 视觉大模型降级）**，再由 **AI 需求评审**拦截需求歧义、边界缺失与逻辑冲突，随后进入用例生成；
   - **四条高 ROI 资产转化链**：
     1. 浏览器扩展抓包 / `device-agent` 手机抓包 → **一键生成接口用例**；
     2. 单条正向接口用例 → **AI 一键裂变数十条边界/空值/越权/异常负向用例**；
     3. 接口自动化用例 → **一键转为压测脚本（k6 / JMX）**；
     4. 功能用例 / 浏览器录制步骤 → **一键转为 UI 自动化脚本**。
4. **测试日常运维与核数工具箱（并入 `qualityos-env`）**：
   - 内置 **Text2SQL 查测试库**（自然语言直查多表关联核对落库数据）、测试环境日志直查、微服务状态查看/启停、短期内网文件快传（测试包/截图）与团队测试环境统一导航页。

### 3.10 三项关键实战闭环补强

1. **测试环境治理与泳道管控（`qualityos-env` + `env.*` MCP）**：自动化/压测/混沌演练执行前先确定性调用 `env.check_health` 校验环境状态，提供环境占用锁与 MR 临时泳道隔离，避免把“环境挂了”误报成业务 Bug。
2. **生产故障 → 知识库 & 回归用例反哺飞轮**：线上 P0/P1 故障经 `obs.*` RCA 复盘后，自动将根因写入 Q08 `DEFECT_HISTORY` 知识库并触发 `PR-CaseGen` 生成防复发回归用例进入草稿箱，保证同类线上故障不再二次逃逸。
3. **双轨代码接入闭环**：
   - `PR-CaseGen`（功能用例）：`git.*` MCP（GitHub 官方只读 / CODING 薄封装）零 Clone 读 MR Diff + 关联需求 → `search_qa_knowledge` → `case.*` 查存量去重 → `qa.test_cases.v1` → `case.*` 写草稿箱；
   - `PR-TestGen`（自动化代码）：`precision.*` 找未覆盖变更 → 临时容器/Worktree 按需浅克隆写测 + 跑测 + `Auto-Heal` → 跑绿经 `git.*` MCP 提 MR。

---

## 4. `qualityos-agent` 本仓库改造全景与当前进度

> 截至 2026-12-30，**`qualityos-agent` 引擎改造 Q01–Q09 已全线验收并完成独立复查合并至 `main`**（双轨 Flyway 最新 **V31**，全量门禁 `mvn -B clean verify`：**Surefire 2,724 + Failsafe 15 = 2,739 项，0 失败、0 错误**）。

| 仓库模块现状（共 13 个 `qualityos-*` 模块） | 职责 |
| --- | --- |
| **既有并强化 11 个模块** | `core`、`provider`（多模态 Vision + JSON Schema 强约束）、`memory`（双模隔离）、`tool`（Docker 容器沙箱 + MCP 契约校验）、`channel-cli`、`web`（含 Vue 3 调试台与工作流视图）、`storage`（SQLite/PG 双轨 V1–V31）、`cli`（`qos-agent`）、`boot`、`knowledge`（V23 + V29 测开知识库增强）、`persona` |
| **已落地 2 个测开核心新模块** | `qualityos-workflow`（Q07 / V30，确定性 StateGraph 编排 + 6 条测开模板含零克隆 `PR-CaseGen`）、`qualityos-eval`（Q09 / V31，评测内核 + 14 域 MCP 契约自检） |

---

## 5. 全栈分阶段演进路线图

| 阶段 | 核心目标与交付物 | 关键里程碑 |
| --- | --- | --- |
| **Phase 0（✅ 已完成）** | **Q01 (`066`, V24)**：清理历史课程包袱、11 模块更名 `qualityos-*`、保留 Vue 调试台与知识库 | `mvn -B clean verify` 全绿 |
| **Phase 1（✅ 已完成）** | **引擎内核补强（Q02–Q06）**：双模与项目隔离（Q02 ✅）、JSON Schema 结构化输出（Q03 ✅）、多模态 Vision（Q04 ✅, V26）、异步长任务/Webhook/证据归档（Q05 ✅, V27）、Docker 容器沙箱与跨 Agent 委派（Q06 ✅, V28） | `qualityos-agent` 引擎内核全部就绪 |
| **Phase 2（引擎侧 Q08/Q07/Q09 ✅ → 建设 Hub + 浏览器扩展）** | 1. 引擎侧 **Q08（V29 测开知识库 ✅）**、**Q07（V30 确定性工作流 ✅）** 与 **Q09（V31 评测内核与 MCP 自检 ✅）** 已全线验收（2,739 项测试全绿）<br>2. 建设 **`qualityos-hub` v1**（统一用例管理/三层评审/缺陷与版本/统一 MCP 治理台 + `case.*` MCP）与 **`qualityos-doc-ocr`**（Axure/Tika/OCR + AI 需求评审），接入 GitHub 官方 / CODING 薄封装 `git.*` MCP 与 `qualityos-design`<br>3. 融合上线 **`qualityos-chrome-extension`**（已有 Chrome 抓接口存用例工具 + UI 录制插件 + 登录态复用） | 跑通「需求评审 → MR 零 Clone 生成用例入草稿箱 + Chrome 一键抓包/录制转用例 + CI 失败自动归因」生产闭环 |
| **Phase 3（UI/探索 + 接口/契约/Fuzz + 覆盖率 + 流量回放 + 端侧代理 + 数据环境）** | 1. 建设 **`qualityos-ui`（UI 自动化）** + **`qualityos-explorer`（多画像 AI 仿真探索 + 线上录屏转复现脚本）** 与 **`device-agent`**（真机/scrcpy/手机抓包转用例）<br>2. 建设 **`qualityos-api`**（接口契约/Pact/DDL 仿真 + 异步 MQ/Job + AI 用例裂变 + LLM 智能 Fuzz）<br>3. 建设 **`qualityos-precision`（代码覆盖率平台）**（全量/增量 Git Diff 覆盖率 + `代码行↔用例` 映射 + AST 调用链 + 未覆盖缺口补测）与白盒 **AI 变异测试**（防绿色幻觉）<br>4. 建设 **`qualityos-replay`（AI 流量录制与回放平台）**（子调用 Mock + AI 语义去重 + 智能 Diff 降噪）<br>5. 建设 **`qualityos-data`（造数/挡板/时间穿越/百宝箱+变量 DSL）** 与 **`qualityos-env` + `ops-agent`**（环境锁/自检/Text2SQL/日志取证/服务巡检） | MR 变更实现“增量覆盖率门禁 + 零依赖流量回放 + 变异防假绿 + 资产一键互转 + 自主探索与自愈” |
| **Phase 4（AI 压测 + 捣蛋演练 + 对账/灰度/安全 + AI 度量与评测红队）** | 1. 基于引擎 Q09 内核向上建设独立 **`qualityos-eval-platform`（AI 评测与红队对抗平台）**（黄金集/多模型 A/B/AI 红队大盘）<br>2. 建设 **`qualityos-perf` + `perf-agent`（AI 智能压测平台）**（接口用例一键转压测 + AI 建模 + 分布式施压硬熔断 + AI 瓶颈诊断）<br>3. 建设 **`qualityos-chaos`（混沌工程与捣蛋演练平台）**（三层故障注入 + 爆炸半径与秒级自动止损 + AI 剧本编排与 GameDay 复盘）<br>4. 建设 **`qualityos-recon`（数据一致性与对账）**、**`qualityos-canary`（线上拨测与灰度验收）**、**`qualityos-sec`（IAST 灰盒 + 越权并发防刷）**<br>5. 在 `qualityos-hub` 上线 **质量与 AI 效能度量 BI 中心（`metrics.*` MCP + ChatBI 周报 + AI ROI 统计）** 并打通线上事故反哺飞轮 | 建成覆盖全生命周期、端到端闭环的完整 QualityOS 工程体系 |
| **Phase 5（独立官网与生态发布）** | 独立建仓 **`qualityos-docs`**（VitePress / Docusaurus）：发布 QualityOS 全景架构、各子平台文档、14 域 MCP 接入指南与实战案例 | 形成可对外开源/展示的完整测开技术体系门面 |

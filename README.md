<!-- markdownlint-disable MD033 MD041 -->

<p align="center">
  <img src="docs/images/logo.svg" alt="QualityOS：Java 原生的测开智能体与 Agent 运行时引擎" width="128">
</p>

<h1 align="center">QualityOS (<code>qualityos-agent</code>)</h1>

<p align="center">
  <strong>以测试开发与质量保障为主业，同时兼容普通通用 Agent 与内嵌 Vue 3 调试台。</strong><br>
  Java 原生的自托管智能体运行时（Agent Harness Runtime）—— 11 个 <code>qualityos-*</code> 模块（含知识库 V23、角色预设库、评测套件与双轨 V24 迁移），单可执行 JAR 即可驱动 CLI（<code>qos-agent</code>）、REST/SSE 与控制台。
</p>

<p align="center">
  <a href="https://github.com/wychmod/qualityos-agent/releases"><img src="https://img.shields.io/github/v/release/wychmod/qualityos-agent?label=Release&color=brightgreen" alt="Release"></a>
  <a href="https://github.com/wychmod/qualityos-agent/actions/workflows/ci.yml"><img src="https://github.com/wychmod/qualityos-agent/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <img src="https://img.shields.io/badge/JDK-21%2B-orange" alt="JDK 21+">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F" alt="Spring Boot 3.5">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue" alt="Apache License 2.0"></a>
</p>

<p align="center">
  <strong>简体中文</strong> | <a href="README.en.md">English</a>
</p>

<p align="center">
  <a href="https://github.com/wychmod/qualityos-agent/releases">Releases</a> ·
  <a href="#核心特性">核心特性</a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="#一个-agent-长什么样">Agent 定义</a> ·
  <a href="#架构">架构</a> ·
  <a href="docs/requirements/qualityos/README.md">测开路线图 (Q01–Q09)</a> ·
  <a href="#文档">文档</a> ·
  <a href="CONTRIBUTING.md">参与贡献</a>
</p>

<!-- markdownlint-enable MD033 MD041 -->

---

**当前版本：QualityOS v0.2.0（11 模块内核，已完成 Q01 瘦身与全线更名）**，基于 JDK 21、Spring Boot 3.5、Apache 2.0 协议。默认使用 SQLite 和本地工作区（`.qualityos/qualityos.db`），单可执行 JAR（`qualityos-boot-0.2.0.jar`）即可启动 `qos-agent` CLI、REST/SSE 接口、本地知识库检索、回归评测套件与内嵌 Vue 3 调试台。全栈测开演进路线（Q01–Q09）见 [docs/requirements/qualityos/README.md](docs/requirements/qualityos/README.md)。

> **边界提示**：配置外部模型、MCP 工具或通知渠道时，相应数据会发送到所配置的外部服务，部署前请核对数据流向。独立官网与文档站（`qualityos-docs`）规划在 Phase 5 独立建仓。

## 为什么是 QualityOS

在生态分层中，QualityOS（`qualityos-agent`）守住**可审计、私有可控的 Agent 运行时（Agent Harness Runtime）**这一层，并重点面向测试开发与质量保障场景：

- **LLM 开发框架**（如 Spring AI、LangChain4j）提供 SDK，仍需自行搭建运行环境、调度、审批与审计；
- **云端编排平台**（如 Dify、Coze）面向可视化流程，常绑定云端托管与专有状态；
- **QualityOS** 提供可私有部署的 **Java 原生智能体运行时**：复用企业现有的 JDK / Spring Boot 运维体系，用文件目录定义 Agent，以单进程统一承载多个测开 Agent 与通用 Agent 的推理、工具执行、知识检索、记忆、调度、审批和全链路审计。

> **核心公式**：`自然语言 (AGENT.md) + Memory + Knowledge + Tool / MCP + Skill + 定时调度 + 沙箱审计 = 一个可治理的 Agent`

## 核心特性

- **目录即 Agent**：每个 Agent 对应 `.qualityos/agents/<name>/AGENT.md`（YAML frontmatter 声明模型、工具、知识库绑定、定时任务，Markdown 正文写指令），零后端代码即可并存运行多个 Agent。
- **内置人格库（12 预设 + 自定义）**：内置含 `qa-engineer`、`security-auditor`、`sre-troubleshooter`、`code-reviewer`、`general-assistant` 等 12 个跨分类预设，支持 CLI / REST / 控制台以 copy-in 模式预览并实例化为独立 Agent。
- **本地知识库（V23）**：支持 6 类文档解析、标题感知切分、SHA-256 去重与两段式双缓冲索引，提供关键词 + 向量 RRF 混合召回；Agent 绑定知识库后可通过 `retrieve_knowledge` 工具检索，未绑定知识库默认拒绝。
- **自研可控 ReAct 引擎**：禁用 Spring AI 自动工具执行，由运行时显式控制上下文预算、迭代上限、工具调度、费用估算与检查点恢复（`--resume`）。
- **丰富内置工具 + MCP 接入**：涵盖文件读写与检索、Shell（支持实时输出与参数级授权）、HTTP/Web、记忆、通知、人工交互、会话待办（`session_todos`）与只读工单委派，并支持标准 MCP Server 扩展。
- **应用层沙箱与审批复检**：路径、命令、网络白名单校验；敏感操作可挂起等待审批，在批准后执行前进行二次目标与权限复检，并提供写文件 Diff 预览。
- **单 JAR 同进程托管三面**：同一进程同时提供终端 CLI（`qos-agent chat` / `run` / `eval`）、REST + SSE + OpenAPI 与内嵌 Vue 3 调试台（`/admin/`，支持中英切换）。
- **双层记忆与全链路审计**：会话历史与长期记忆（Markdown / SQLite）分离；全部模型调用（`llm_calls`）与工具调用（`tool_invocations`）落库，支持按运行、会话或 `traceId` 回查及固定题库回归评测（`eval`）。

## 快速开始

### 方式一：从源码构建并离线验证（无需 API Key）

在仓库根目录执行（需 Maven 3.9+、JDK 21，离线验收脚本需 Python 3.9+）：

```bash
mvn -B clean verify
python3 examples/quickstart/verify.py qualityos-boot/target/qualityos-boot-0.2.0.jar
```

> Windows 可将 `python3` 替换为 `py -3` 或 `python`。

`verify.py` 会在临时目录启动内置 `mock` 模型，无需密钥，依次验证：CLI 版本与工具调用 → 回环 Web 服务未授权返回 `401` → 认证后写入记忆 → 按会话核对 SQLite（`.qualityos/qualityos.db`）中的模型与工具审计记录。成功时最后一行以 `PASS` 开头，随后自动停服并清理临时目录。

### 方式二：留下工作区、打开调试台并接入真实模型

如需保留本地工作区、打开 `/admin/` 调试台或接入 OpenAI 兼容 / DeepSeek / Ollama 等真实模型，请按 [单机验证与部署指南](examples/quickstart/README.md) 操作：

- `init` 创建 `.qualityos/` 目录结构；
- `profile create` 默认生成最小骨架，加 `--persona <id> --provider <name>` 则从人格库 copy-in 实例化独立 Agent（例如 `--persona qa-engineer`）；
- 默认 Provider 列表为空，需先在配置中登记与 `AGENT.md` 同名的 Provider（省略 `--model` 时使用该 Provider 的 `default-model`），确认 Agent 加载成功后再执行 `chat --profile <name>` 或 `serve`。

## 一个 Agent 长什么样

每个 Agent 就是一个目录（`.qualityos/agents/<name>/AGENT.md`）：YAML frontmatter 定义元信息、模型、工具权限、知识库绑定与定时计划，Markdown 正文描述任务指令。例如一个每日构建回归巡检 Agent：

```markdown
---
name: nightly-qa-gate
description: 每日质量门禁与变更回归摘要
identity:
  agent_name: QualityOS 质量门禁助手
provider:
  name: deepseek
  model: deepseek-chat
  temperature: 0.0
tools: [http_get, read_file, notify]
schedules:
  - id: daily-gate
    cron: "0 0 8 * * *"
    zone: Asia/Shanghai
    message: 拉取最新构建质量摘要并输出风险清单，通过通知渠道推送。
---

收到质量巡检任务时，先调用 `http_get` 或 `read_file` 获取真实构建与测试结果，归纳失败用例、变更影响范围与阻塞项，再通过已注册的 `notify` 渠道推送报告。数据源异常时如实上报，不编造结论。
```

公共 Skill 存放在 `.qualityos/skills/<name>/`，通过 Agent 目录下 `skills/` 的受控相对软链接按需绑定，无需写进 frontmatter。

## 可以做什么

| 任务 | 入口与边界 |
| --- | --- |
| 交互与单次执行 | `chat` 本地交互；`run -a <name> -m <message> --output json2` 返回结构化终态。支持 `--skill` 点名已绑定 Skill、`--cost` 按配置估算费用、`--resume` 从符合条件的检查点恢复。 |
| 控制台与 API 集成 | `serve` 同进程提供 Vue 3 调试台（`http://127.0.0.1:8080/admin/`，含会话、工具、人格库、知识库、Hooks、审批与审计回查）、REST API、运行事件 SSE 与 Swagger UI（`http://127.0.0.1:8080/swagger-ui.html`）。 |
| 人格库 | 内置 12 个只读预设，自定义人格存于 `.qualityos/personas/<id>/PERSONA.md`，可用 `persona list/show/create/delete`、`/api/v1/personas` 或 `/admin/personas` 管理；`profile create <agentName> --persona <id> --provider <name> [--model <model>]` 以 copy-in 写入独立 `AGENT.md`。 |
| 知识库 | `qos-agent kb list/create/import/search/rebuild/delete`、`/api/v1/knowledge-bases` 与 `/admin/knowledge` 管理本地知识库。支持 6 类文档、标题感知切分、SHA-256 去重、两段式双缓冲索引、关键词 + 向量 RRF 混合召回；Agent 绑定后可通过 `retrieve_knowledge` 工具检索，未绑定默认拒绝。 |
| 定时任务 | 在 `AGENT.md` 中声明 cron，正文按注册名引用通知渠道。通过 `/api/v2/schedules` 与控制台可试跑、启停和查看执行历史（原 v1 `/api/v1/schedules` 已于 Q01 移除）。 |
| 审批、委派与审计 | 工具调用受授权和白名单约束，可挂起等待审批并在执行前二次复检。同 Agent 可委派只读工单，跨 Agent 与异步委派默认关闭。支持按运行、会话或 `traceId` 回查审计。 |
| 回归评测 | `eval --suite evals/suite-001/questions.yaml --agent <name>` 可与基线对照回归，配置说明见 [题库说明](evals/suite-001/README.md)。 |

## 架构

CLI、HTTP 与调度共享同一进程。加载器把 `.qualityos/agents/<name>/AGENT.md` 解析为 Profile；运行时组装上下文、记忆和按 Agent 绑定的知识库检索结果，自研 ReAct 循环显式调用 Provider，工具由 `ToolExecutor` 调度（禁用 Spring AI 自动工具执行）；模型调用写入 `llm_calls`，工具调用写入 `tool_invocations`，会话历史、长期记忆和索引代独立管理。

![QualityOS 单机架构](docs/images/architecture.svg)

### 已交付模块（11 个 Maven 模块）

父 POM（`com.qualityos:qualityos-agent-parent`）包含 11 个 `qualityos-*` 模块；Flyway 双轨迁移（SQLite / PostgreSQL）当前最高版本为 **V24**（V23 知识库五表 + FTS5/`tsvector` 索引，V24 移除已废弃的 `team_tasks` 表并保留 `session_todos`）。

| 模块 | 职责 |
| --- | --- |
| `qualityos-cli`、`qualityos-channel-cli`、`qualityos-web` | Picocli 命令行（`qos-agent`）、终端交互、REST/SSE 接口与内嵌 Vue 3 调试台 |
| `qualityos-core` | Agent 与 Skill 加载、运行协调、ReAct 引擎、上下文预算、审批、委派、检查点与调度 |
| `qualityos-persona` | 12 个内置只读人格预设、自定义 `PERSONA.md` CRUD 与 copy-in 实例化 |
| `qualityos-knowledge` | 6 类格式解析、标题感知切分、两段式双缓冲索引、关键词 + 向量 RRF 检索与 `retrieve_knowledge` 工具 |
| `qualityos-provider`、`qualityos-tool`、`qualityos-memory` | 显式模型映射、内置工具与 MCP Client、应用层沙箱、双层记忆（Markdown / SQLite） |
| `qualityos-storage`、`qualityos-boot` | JPA 与 Flyway 双轨迁移（至 V24）、依赖装配与单可执行 JAR |

### 人格库与 Agent / Skill 关系

内置 12 个只读预设：`qa-engineer`、`code-reviewer`、`security-auditor`、`sre-troubleshooter`、`software-engineer`、`system-architect`、`data-analyst`、`product-analyst`、`research-assistant`、`support-specialist`、`technical-writer`、`general-assistant`。

- **Agent vs Skill**：Agent 决定任务边界、定时调度与权限，Skill 提供可复用的步骤和参考资料（通过 `skills/` 下受控相对软链接绑定）。
- **人格库（Copy-in）**：实例化后生成独立的 `.qualityos/agents/<agentName>/AGENT.md`，之后修改或删除源人格不会影响既有 Agent；内置人格不可改删，路径穿越、软链越界和明文凭据键会被拒绝。

```bash
qos-agent persona list --source builtin --category engineering
qos-agent persona show qa-engineer
qos-agent persona create team-qa --file ./PERSONA.md
qos-agent profile create qa-bot --persona team-qa --provider <name>
qos-agent persona delete team-qa --yes
```

### 本地知识库

知识库把文档与索引代分开：先在 `STAGING` 代完成解析、切分和向量化，全部成功后再原子切换 `ACTIVE`，失败不会清空旧索引。默认 `qualityos.embedding.enabled=false`，开箱即用以关键词检索降级运行；启用 embedding provider（`openai`、`dashscope` 或离线 `mock`）后激活语义 / 混合检索。

```bash
qos-agent kb list
qos-agent kb create --name qa-docs
qos-agent kb import kb_xxx .qualityos/knowledge/imports/guide.md
qos-agent kb search kb_xxx "接口规范"
qos-agent kb rebuild kb_xxx
qos-agent kb delete kb_xxx --yes
```

导入路径必须位于默认导入根 `<workspace>/knowledge/imports/` 内（默认工作区为 `.qualityos/`）；根目录外的路径会被拒绝。

![Agent 和 Skill 的关系](docs/images/docs-agent-vs-skill.svg)

> **调试台构建说明**：前端源码位于 `qualityos-web/src/main/frontend/`，静态产物随仓库提交到 `qualityos-web/src/main/resources/static/admin/`，Maven 打包时直接复用；修改前端后需在前端目录执行 `npm ci && npm run build` 并提交更新后的静态产物。

## 部署边界

- **网络与认证**：默认仅绑定 `127.0.0.1`（需显式配置 `SERVER_ADDRESS` 才对其他主机开放）。安全模式默认 `enforced` 且令牌列表为空，会话与运行等受保护入口需要凭证；控制台访问令牌保存在本机浏览器。
- **管理面与沙箱边界**：Agent 文件管理与白名单管理等接口需要部署层限制访问；白名单管理默认开启，可通过 `QUALITYOS_SANDBOX_ADMIN_ENABLED=false` 关闭。跨机访问前请对整站配置认证、TLS 与访问控制。应用层路径、网络与命令规则不提供操作系统级隔离。
- **升级与数据库**：单机升级前请停服并备份工作区与数据库。SQLite 与 PostgreSQL 均提供双轨 Flyway 迁移（至 V24）。依赖扫描的已记录例外见 [抑制清单](config/dependency-check-suppressions.xml)。

## 路线图

QualityOS 全栈测开体系采用 Q01–Q09 渐进式演进（总索引见 [docs/requirements/qualityos/README.md](docs/requirements/qualityos/README.md)）：

| 阶段 | 状态 | 内容 |
| --- | --- | --- |
| **Q01 · 瘦身与全线更名（v0.2.0）** | 已完成 | 移除课程展示资产、Mem0、v1 调度与 `team_tasks`（V24），11 模块（含知识库 V23、人格库、评测套件）与控制台统一迁移至 QualityOS |
| **Q02 · 双模隔离与项目工作区** | 规划中 | `general` / `qa` 双模式切换、`projects` 隔离与项目级记忆/知识/工具边界（V25） |
| **Q03–Q06 · 测开核心能力闭环** | 规划中 | 需求解析与测试用例生成、Git 变更影响分析、API/UI 自动化执行编排与自愈、缺陷归因与质量门禁报告（V26–V30） |
| **Q07–Q09 · 流水线集成与评测增强** | 规划中 | CI/CD Webhook 与质量门禁接入、领域知识 RAG 强化、测开评测套件与 MCP 工具包（V31） |
| **Phase 5 · 独立官网** | 规划中 | 独立建仓 `qualityos-docs` 承载官网与用户文档 |

## 文档

| 文档 | 内容 |
| --- | --- |
| [QualityOS 测开演进 PRD 总索引](docs/requirements/qualityos/README.md) | Q01–Q09 功能拆分、验收标准与 Harness 验证清单 |
| [Q01 验收报告](specs/066-qualityos-slim-rebrand/acceptance-report.md) | 066 瘦身与全线更名验收记录与门禁实证 |
| [单机验证与部署指南](examples/quickstart/README.md) | 离线验收、保留本地工作区、打开调试台与接入真实模型 |
| [回归评测题库说明](evals/suite-001/README.md) | `qos-agent eval` 固定评测与基线对照方法 |
| [单节点发布验收报告](specs/060-single-node-release/acceptance-report.md) | v0.2.0 发布门槛与单机基线验收 |
| [技术方案](docs/TechnicalSolution.md) | 架构、模块划分与接口设计（编码权威依据） |
| [需求分析与验收目标](docs/DemandAnalysis.md) | 核心需求、数据模型与里程碑定义 |
| [行业调研](docs/IndustryResearch.md) | Agent 运行时格局与 Java 生态定位 |
| [AI 编程协作指南](docs/AiProgrammingGuide.md) | Spec-Kit 驱动的开发与验收流程 |
| [AGENTS.md](AGENTS.md) | 仓库级工程约束与 AI coding agent 必读指南 |

## 参与贡献

欢迎通过 Issue 与 Pull Request 参与讨论和共建，提交规范与流程见 [CONTRIBUTING.md](CONTRIBUTING.md)。在本仓库工作的 AI coding agent 请先阅读 [AGENTS.md](AGENTS.md)。

## 许可证

按 [Apache License 2.0](LICENSE) 发布。

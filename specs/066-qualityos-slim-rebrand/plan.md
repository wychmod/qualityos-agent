# Implementation Plan: QualityOS 仓库瘦身、去包袱与全线更名（Q01）

**Branch**: `feat/qualityos-rebrand` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/042-qualityos-slim-rebrand/spec.md`

## Summary

在 `feat/qualityos-rebrand` 分支分两段安全落地 Q01：**先精准瘦身（US1）再原子更名（US2 → US3 → US4）**。先移除原课程展示资产（`website/`、`design/`、`examples/lesson31/`、`docs/sableos.md`、`docs/sable-labs.md`、`pages.yml`）、Mem0 外部记忆适配器、v1 废弃调度控制器与团队任务看板（含 Flyway 双轨 `V21__drop_team_tasks_tables.sql`），保留单会话 `session_todos` 与全部核心运行时能力（018–040）；随后将 9 个 Maven 模块、Java 包名（`com.qualityos.*`）、配置与环境变量前缀（`qualityos.*` / `QUALITYOS_*`）、CLI 命令（`qos-agent`）与 Vue 调试控制台品牌全线统一为 QualityOS，并以 `mvn -B clean verify`、`npm ci && npm run build`、无头 Fat JAR 烟雾验收及零残留静态扫描收口。

## Technical Context

**Language/Version**: Java 21（Oracle JDK 21.0.3，Maven 锁定 Java 21 目标）+ TypeScript / Vue 3 / Vite（Node v24.18.0，npm 11.16.0）

**Primary Dependencies**: Spring Boot 3.5.16、Spring AI 1.1.8（仅 Provider 抽象与 `@Tool` schema 生成，禁用自动执行）、Spring AI Alibaba 1.1.2.4-security-fix、MCP Java SDK 1.1.4、Picocli 4.7.7、Flyway、Spring Data JPA、ArchUnit 1.4.1

**Storage**: SQLite（默认本地/CI 档，WAL + `IMMEDIATE`）与 PostgreSQL（双轨 Flyway 迁移 `db/migration/{vendor}/V1..V21`）

**Testing**: JUnit 5 + Surefire + Failsafe + Spotless + 阿里 P3C（PMD 6.55）+ Checkstyle + SpotBugs/FindSecBugs + ArchUnit；统计口径统一以 `target/surefire-reports/TEST-*.xml` 及 Maven `Results: Tests run:` 为准

**Target Platform**: Windows / Linux / macOS 单二进制 Fat JAR（`qualityos-boot`），兼顾 CI 无 TTY `qos-agent run` 与 Web API / Vue 调试台 `qos-agent serve`

**Project Type**: Maven 9 模块聚合工程 + 内嵌 Vue 3 管理/调试控制台（构建产物入库 `qualityos-web/src/main/resources/static/admin/**`）

**Performance Goals**: 不引入额外运行时开销；重构后启动时间、API 延迟、虚拟线程并发语义与既有基线持平或更轻

**Constraints**:
- 不修改 V1–V20 历史 Flyway SQL 文件（防 checksum 破坏）
- 不触碰 `.agents/worktrees/*`、`specs/001-*`~`041-*`、`docs/reports/`、`docs/class copy/`
- 不修改 `.specify/memory/constitution.md`（AI 无权自改宪章）
- `qualityos-core` 保持零反向依赖、`Tool` 保持唯一模块、唯一 `TaskDecorator` 不变

**Scale/Scope**: 涉及约 1,245 个源码/配置/测试文件重命名与包迁移，删除约 45 个冗余类/测试及 3 个顶层目录，修改约 15 个 Vue 前端源文件并重编译入库

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 宪章原则 | 检查结果 | 核查说明 |
| --- | --- | --- |
| **I. JDK 21 + Spring Boot 3.x 单体** | PASS | 保持 JDK 21 + Spring Boot 3.5.16 + 9 模块 Fat JAR 与虚拟线程，无微服务拆分 |
| **II. 自实现 ReAct 循环** | PASS | `ReActLoop` 完整迁至 `com.qualityos.core.react`，零改动循环机制 |
| **III. Spring AI 只用一半** | PASS | 继续禁用自动 tool 执行，所有调度仍经 `ReActLoop` + `ToolExecutor` |
| **IV. Provider 显式映射** | PASS | 显式 provider name 映射表原样迁移，无类型扫描 |
| **V. Tool 三档接入且只有一个模块** | PASS | `sableos-tool` 更名为唯一模块 `qualityos-tool`，未拆分 |
| **VI. 审计 day one 落库** | PASS | `llm_calls` / `tool_invocations` / `sessions` 及 V1–V20 审计链完整保留 |
| **VII. Sandbox 接口先行** | PASS | `Sandbox` + `WhitelistSandbox` + `ToolSandboxWiringTest` 原样保留并迁移包名 |
| **VIII. 范围收敛与依赖倒置** | PASS | Q01 只做瘦身与更名，不塞入 Q02–Q09 扩展需求；`qualityos-core` 保持零反向依赖 |
| **IX. 可演示 Demo 与 Analyze** | PASS | US1–US4 均具备独立可实跑测试与 Fat JAR/Vue 演示验证；每步执行一致性分析 |
| **治理：宪章只读条款** | PASS（带记录） | `.specify/memory/constitution.md` 原文仍含 `SableOS` / `sableos-*` 字样；严格遵循“AI agent 无权自行修改宪章”，Q01 不触碰该文件，仅在 `AGENTS.md` 与验收报告注明待项目方决定是否后续批准修订宪章 v1.1.0 |

## Project Structure

### Documentation (this feature)

```text
specs/042-qualityos-slim-rebrand/
├── spec.md                              # Feature 规格
├── plan.md                              # 本文件
├── research.md                          # Phase 0 关键决策与风险收敛
├── data-model.md                        # V21 数据库变更与留存表模型
├── quickstart.md                        # 可执行端到端验收指南（对应 TC-Q01-01..06）
├── contracts/
│   └── rebrand-and-removals.md          # 坐标/包名/配置/CLI/下线接口精确契约
├── checklists/
│   └── requirements.md                  # 规格质量自检
└── tasks.md                             # 按 US1–US4 组织的可执行任务清单
```

### Source Code (repository root after Q01)

```text
pom.xml                                  # com.qualityos:qualityos-agent-parent
qualityos-core/                          # com.qualityos.core.* (保留 session_todos, 删除 TeamTask)
qualityos-provider/                      # com.qualityos.provider.*
qualityos-memory/                        # com.qualityos.memory.* (仅保留 Markdown + SQLite, 删除 Mem0)
qualityos-tool/                          # com.qualityos.tool.* (删除 TeamTaskTools)
qualityos-channel-cli/                   # com.qualityos.channel.cli.*
qualityos-web/                           # com.qualityos.web.* (删 LegacySchedule/TeamTask Controller; 保留并更名 Vue 前端)
qualityos-storage/                       # com.qualityos.storage.* (新增双轨 V21; 删除 TeamTask JPA 实体/Repo)
qualityos-cli/                           # com.qualityos.cli.* (QualityOsCli / qos-agent)
qualityos-boot/                          # com.qualityos.boot.* (QualityOsApplication; 删除 TaskConfiguration)
docs/                                    # 保留正式文档 + docs/requirements/qualityos/; 删 sableos.md / sable-labs.md
.github/workflows/ci.yml                 # 仅保留 CI 门禁，删除 pages.yml
```

**Structure Decision**: 维持现有 9 模块 Maven 拓扑与内嵌 Vue 调试台架构不变，仅做精准删除与全量目录/坐标/包名更名，确保改名本身可原子回归、不混入架构重写风险。

## Complexity Tracking

> 无宪章违规项，无需例外豁免。

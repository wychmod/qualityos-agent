<!-- markdownlint-disable MD033 MD041 -->

<p align="center">
  <img src="docs/images/logo.svg" alt="QualityOS: Self-hosted Java QA &amp; Agent Runtime" width="128">
</p>

<h1 align="center">QualityOS (<code>qualityos-agent</code>)</h1>

<p align="center">
  <strong>Built primarily as a QA &amp; Quality Assurance Agent Runtime, while remaining compatible with general-purpose Agents and the embedded Vue 3 debug console.</strong><br>
  A Java-native, self-hosted Agent Harness Runtime with 11 <code>qualityos-*</code> modules (including Knowledge Base V23, Persona Presets, Eval Suite, and dual-track V24 migrations).
</p>

<p align="center">
  <a href="https://github.com/wychmod/qualityos-agent/releases"><img src="https://img.shields.io/github/v/release/wychmod/qualityos-agent?label=Release&color=brightgreen" alt="Release"></a>
  <a href="https://github.com/wychmod/qualityos-agent/actions/workflows/ci.yml"><img src="https://github.com/wychmod/qualityos-agent/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <img src="https://img.shields.io/badge/JDK-21%2B-orange" alt="JDK 21+">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F" alt="Spring Boot 3.5">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue" alt="Apache License 2.0"></a>
</p>

<p align="center">
  <a href="README.md">简体中文</a> | <strong>English</strong>
</p>

<p align="center">
  <a href="https://github.com/wychmod/qualityos-agent/releases">Releases</a> ·
  <a href="#key-features">Features</a> ·
  <a href="#quick-start">Quick Start</a> ·
  <a href="#what-an-agent-looks-like">Agent Format</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="docs/requirements/qualityos/README.md">QA Roadmap (Q01–Q09)</a> ·
  <a href="#documentation">Docs</a> ·
  <a href="CONTRIBUTING.md">Contributing</a>
</p>

<!-- markdownlint-enable MD033 MD041 -->

---

**Current release: QualityOS v0.2.0 (11-module kernel, Q01 slimmed & rebranded)** — JDK 21, Spring Boot 3.5, Apache License 2.0. Uses SQLite and a local workspace (`.qualityos/qualityos.db`) by default, serving the `qos-agent` CLI, REST/SSE APIs, local knowledge base, regression eval suite, and embedded Vue 3 debug console from a single executable JAR (`qualityos-boot-0.2.0.jar`). See [QualityOS QA Roadmap (Q01–Q09)](docs/requirements/qualityos/README.md).

> **Scope notice**: When you configure external LLM providers, MCP servers, or notification webhooks, relevant data is sent to those services — review data flows before deploying. A standalone official website and docs portal (`qualityos-docs`) is planned for Phase 5 in a separate repository.

## Why QualityOS

QualityOS (`qualityos-agent`) owns the **auditable, self-hosted Agent runtime (Agent Harness Runtime)** layer in the AI stack, with a primary focus on QA and software quality engineering:

- **LLM frameworks** (Spring AI, LangChain4j) give you libraries, leaving you to build hosting, scheduling, approvals, and audit trails yourself;
- **Cloud workflow builders** (Dify, Coze) focus on hosted visual flows and often tie state to a cloud platform;
- **QualityOS** gives Java and QA teams a **self-hosted Agent runtime**: plug into existing JVM / Spring Boot operations, define QA and general-purpose Agents as plain directories, and govern reasoning loops, tools, knowledge retrieval, memory, schedules, approvals, and full audit trails in one process.

> **Core formula**: `Natural Language (AGENT.md) + Memory + Knowledge + Tools / MCP + Skills + Schedules + Sandbox & Audit = A Governable Agent`

## Key Features

- **Directory-as-Agent**: Each Agent lives at `.qualityos/agents/<name>/AGENT.md` (YAML frontmatter for provider, tools, knowledge bindings, and schedules; Markdown body for instructions). Run multiple Agents side by side with zero backend boilerplate.
- **Built-in Persona Library (12 presets + custom)**: Includes `qa-engineer`, `security-auditor`, `sre-troubleshooter`, `code-reviewer`, `general-assistant`, and 7 more presets across 9 categories, with CLI, REST, and Console copy-in instantiation into standalone Agents.
- **Local Knowledge Base (V23)**: Parses 6 document formats, splits with heading awareness, deduplicates by SHA-256, and builds a two-stage double-buffered index with hybrid keyword + vector RRF retrieval via `retrieve_knowledge` (unbound knowledge bases are denied by default).
- **Custom, Controllable ReAct Loop**: Spring AI automatic tool execution is intentionally disabled. QualityOS explicitly manages context budgets, iteration limits, tool dispatch, cost estimation, and checkpoint resumption (`--resume`).
- **Built-in Tools + MCP**: File I/O and search, shell (with live output streaming and argument-level authorization), HTTP/web, memory, notifications, human-in-the-loop prompts, session todos (`session_todos`), and read-only delegation — plus external MCP Server integration.
- **Application-Layer Sandbox & Approval Recheck**: File path, shell command, and network allowlists; sensitive tool calls can pause for approval with write-diff previews and are re-verified for target and permission drift right before execution.
- **Single-JAR Triple Surface**: One process delivers the `qos-agent` CLI (`chat` / `run` / `eval`), REST + SSE + OpenAPI, and an embedded Vue 3 debug console (`/admin/`, EN/ZH).
- **Two-Layer Memory & Full Audit Trail**: Separate session history and pluggable long-term memory (Markdown / SQLite); every model call (`llm_calls`) and tool call (`tool_invocations`) is persisted and queryable by run, session, or `traceId`, paired with baseline regression evaluations (`eval`).

## Quick Start

### Option 1: Build from Source & Offline Verification (No API Key Required)

Requires Maven 3.9+, JDK 21, and Python 3.9+ (for the verification script):

```bash
mvn -B clean verify
python3 examples/quickstart/verify.py qualityos-boot/target/qualityos-boot-0.2.0.jar
```

> On Windows, replace `python3` with `py -3` or `python`.

`verify.py` uses the built-in `mock` provider in a temporary directory: it verifies CLI version and tool calls, starts the loopback web server, confirms unauthenticated requests return `401`, writes memory after authentication, and verifies SQLite (`.qualityos/qualityos.db`) model and tool audit records. A passing run ends with `PASS`, shuts down cleanly, and removes the temporary workspace.

### Option 2: Persistent Workspace, Debug Console & Real Models

See the [single-node deployment guide](examples/quickstart/README.md) to keep a persistent workspace, open `/admin/`, or connect OpenAI-compatible / DeepSeek / Ollama models:

- `init` creates the `.qualityos/` directory layout;
- `profile create` scaffolds a minimal Agent by default, or copies a persona into an independent Agent with `--persona <id> --provider <name>` (e.g., `--persona qa-engineer`);
- The default provider list is empty — register a provider matching `AGENT.md` first (when `--model` is omitted, the provider's `default-model` is used), confirm the Agent loads cleanly, and start with `chat --profile <name>` or `serve`.

## What an Agent Looks Like

Each Agent is defined in `.qualityos/agents/<name>/AGENT.md` — YAML frontmatter declares metadata, model provider, tool permissions, knowledge bindings, and cron schedules; the Markdown body holds task instructions:

```markdown
---
name: nightly-qa-gate
description: Daily quality gate and regression summary
identity:
  agent_name: QualityOS Gate Assistant
provider:
  name: deepseek
  model: deepseek-chat
  temperature: 0.0
tools: [http_get, read_file, notify]
schedules:
  - id: daily-gate
    cron: "0 0 8 * * *"
    zone: Asia/Shanghai
    message: Fetch the latest build quality summary, list risks, and notify the channel.
---

When triggered, call `http_get` or `read_file` first to gather actual build and test results, summarize failing cases, impacted scope, and blockers, then send the digest via the registered `notify` channel. Report failures honestly without fabricating results.
```

Shared Skills live in `.qualityos/skills/<name>/` and are attached via controlled relative symlinks under each Agent's `skills/` directory rather than frontmatter.

## What You Can Do

| Capability | Entry Points & Boundaries |
| --- | --- |
| Interactive & one-shot runs | `chat` for interactive CLI; `run -a <name> -m <message> --output json2` for structured terminal results. Supports `--skill`, `--cost` estimation, and `--resume` from eligible checkpoints. |
| Console & API integration | `serve` hosts the Vue 3 console (`http://127.0.0.1:8080/admin/`, including sessions, tools, personas, knowledge bases, hooks, operations, and audit), REST APIs, run event SSE, and Swagger UI (`http://127.0.0.1:8080/swagger-ui.html`). |
| Persona library | 12 built-in read-only presets + custom `.qualityos/personas/<id>/PERSONA.md`, managed via `persona list/show/create/delete`, `/api/v1/personas`, or `/admin/personas`. `profile create <agentName> --persona <id> --provider <name> [--model <model>]` instantiates an independent copy-in `AGENT.md`. |
| Knowledge base | Manage local knowledge bases with `qos-agent kb list/create/import/search/rebuild/delete`, `/api/v1/knowledge-bases`, and `/admin/knowledge`. Supports 6 document formats, heading-aware chunking, SHA-256 deduplication, two-stage double-buffered indexing, and hybrid keyword + vector RRF retrieval via `retrieve_knowledge`. |
| Scheduled jobs | Declare cron schedules in `AGENT.md` and reference registered notification channels by name. Manage and test-run via `/api/v2/schedules` and the console (legacy v1 `/api/v1/schedules` was removed in Q01). |
| Approvals, delegation & audit | Tool calls pass through grants and allowlists, can suspend for approval with pre-dispatch recheck, and support same-Agent read-only delegation (cross-Agent and async delegation off by default). Query audits by run, session, or `traceId`. |
| Regression evaluation | Run `eval --suite evals/suite-001/questions.yaml --agent <name>` against baselines; see the [eval suite guide](evals/suite-001/README.md). |

## Architecture

CLI, HTTP, and scheduling share a single JVM process. The loader parses `.qualityos/agents/<name>/AGENT.md` into a `Profile`; the runtime builds context, memory, and Agent-bound knowledge retrieval results, runs its own ReAct loop against the configured provider, and dispatches tools via `ToolExecutor` (with Spring AI auto tool execution disabled). Model calls are recorded in `llm_calls`, tool calls in `tool_invocations`, and session history, long-term memory, and index generations are managed separately.

![QualityOS single-node architecture](docs/images/architecture.svg)

### Delivered Modules (11 Maven Modules)

The parent POM (`com.qualityos:qualityos-agent-parent`) includes 11 `qualityos-*` modules. Dual-track Flyway migrations (SQLite / PostgreSQL) are at **V24** (V23 knowledge base tables + FTS5 / `tsvector` indexes; V24 drops the deprecated `team_tasks` tables while preserving `session_todos`).

| Modules | Responsibilities |
| --- | --- |
| `qualityos-cli`, `qualityos-channel-cli`, `qualityos-web` | Picocli CLI (`qos-agent`), terminal interaction, REST/SSE APIs, and embedded Vue 3 debug console |
| `qualityos-core` | Agent & Skill loading, run orchestration, ReAct loop, context budgeting, approvals, delegation, checkpoints, and scheduling |
| `qualityos-persona` | 12 built-in read-only persona presets, custom `PERSONA.md` CRUD, and copy-in instantiation |
| `qualityos-knowledge` | Six-format parsing, heading-aware chunking, two-stage double-buffered indexing, hybrid keyword + vector RRF retrieval, and `retrieve_knowledge` |
| `qualityos-provider`, `qualityos-tool`, `qualityos-memory` | Explicit model mapping, built-in tools + MCP client, application-layer sandbox, and two-layer memory (Markdown / SQLite) |
| `qualityos-storage`, `qualityos-boot` | JPA + dual-track Flyway migrations (up to V24), auto-configuration, and fat JAR assembly |

### Persona Library & Agent vs. Skill

Built-in read-only presets: `qa-engineer`, `code-reviewer`, `security-auditor`, `sre-troubleshooter`, `software-engineer`, `system-architect`, `data-analyst`, `product-analyst`, `research-assistant`, `support-specialist`, `technical-writer`, and `general-assistant`.

- **Agent vs. Skill**: An Agent owns responsibilities, schedules, and permissions; a Skill supplies reusable steps and reference material via controlled relative symlinks under `skills/`.
- **Copy-in Personas**: Instantiating a persona writes an independent `.qualityos/agents/<agentName>/AGENT.md`; editing or deleting the source persona later never mutates existing Agents. Built-in presets are immutable, and path traversal, symlink escapes, and plaintext secret keys are rejected.

```bash
qos-agent persona list --source builtin --category engineering
qos-agent persona show qa-engineer
qos-agent persona create team-qa --file ./PERSONA.md
qos-agent profile create qa-bot --persona team-qa --provider <name>
qos-agent persona delete team-qa --yes
```

### Local Knowledge Base

The knowledge base keeps documents and index generations separate: parsing, chunking, and embedding happen in a `STAGING` generation, and the runtime atomically switches to `ACTIVE` only after every step succeeds. By default `qualityos.embedding.enabled=false`, running in keyword-retrieval fallback mode; semantic / hybrid retrieval activates after an embedding provider (`openai`, `dashscope`, or offline `mock`) is enabled.

```bash
qos-agent kb list
qos-agent kb create --name qa-docs
qos-agent kb import kb_xxx .qualityos/knowledge/imports/guide.md
qos-agent kb search kb_xxx "API spec"
qos-agent kb rebuild kb_xxx
qos-agent kb delete kb_xxx --yes
```

Import paths must stay inside `<workspace>/knowledge/imports/` (the default workspace is `.qualityos/`); paths outside that root are rejected.

![Relationship between Agents and Skills](docs/images/docs-agent-vs-skill.svg)

> **Debug console build note**: Frontend sources live in `qualityos-web/src/main/frontend/`. Built assets are committed to `qualityos-web/src/main/resources/static/admin/` and packaged directly by Maven; after changing frontend code, run `npm ci && npm run build` inside `qualityos-web/src/main/frontend/` and commit the updated static files.

## Deployment Boundaries

- **Network & auth**: Binds to `127.0.0.1` by default (set `SERVER_ADDRESS` explicitly to listen externally). Security mode defaults to `enforced` with an empty token list — protected session and run endpoints require credentials, and the console stores access tokens in browser local storage.
- **Admin routes & sandbox scope**: Agent file management and allowlist management routes rely on deployment-layer access controls. Allowlist administration is enabled by default and can be disabled with `QUALITYOS_SANDBOX_ADMIN_ENABLED=false`. Put the entire service behind authentication, TLS, and network controls before exposing it off-host. Application-layer path, command, and network rules do not provide OS-level isolation.
- **Upgrades & databases**: Stop the process and back up the workspace and database before upgrading. Dual-track Flyway migrations (up to V24) are provided for both SQLite and PostgreSQL. Documented dependency-check exceptions are listed in [config/dependency-check-suppressions.xml](config/dependency-check-suppressions.xml).

## Roadmap

QualityOS follows an incremental Q01–Q09 QA transformation roadmap (see [docs/requirements/qualityos/README.md](docs/requirements/qualityos/README.md)):

| Stage | Status | Scope |
| --- | --- | --- |
| **Q01 · Slim & Rebrand (v0.2.0)** | Delivered | Removed legacy showcase assets, Mem0, v1 schedules, and `team_tasks` (V24); rebranded all 11 modules (including KB V23, Persona Library, Eval Suite) and Vue console to QualityOS |
| **Q02 · Dual-Mode & Project Isolation** | Planned | `general` / `qa` dual-mode switching, `projects` isolation, and project-scoped memory/knowledge/tools (V25) |
| **Q03–Q06 · Core QA Capabilities** | Planned | Requirement parsing & test case generation, Git change impact analysis, API/UI test execution & self-healing, defect triage & quality gate reporting (V26–V30) |
| **Q07–Q09 · CI/CD & Eval Kit** | Planned | CI/CD webhooks & quality gates, QA RAG enhancements, QA eval suites & MCP kit (V31) |
| **Phase 5 · Standalone Website** | Planned | Dedicated `qualityos-docs` repository for public website & user docs |

## Documentation

> Note: Detailed design and PRD documents under `docs/` are primarily written in Chinese.

| Document | Description |
| --- | --- |
| [QualityOS QA PRD Index](docs/requirements/qualityos/README.md) | Q01–Q09 breakdown, acceptance criteria, and harness verification gates |
| [Q01 Acceptance Report](specs/066-qualityos-slim-rebrand/acceptance-report.md) | Feature 066 slimming & rebrand verification report |
| [Quickstart & Deployment Guide](examples/quickstart/README.md) | Offline verification, persistent workspace setup, console login, and real model config |
| [Evaluation Suite](evals/suite-001/README.md) | Regression testing and baseline comparison via `qos-agent eval` |
| [Single-Node Release Report](specs/060-single-node-release/acceptance-report.md) | v0.2.0 single-node baseline release acceptance |
| [Technical Solution](docs/TechnicalSolution.md) | Architecture, module boundaries, and API contracts |
| [Demand Analysis](docs/DemandAnalysis.md) | Requirements, data model, and milestones |
| [Industry Research](docs/IndustryResearch.md) | Agent runtime landscape and Java ecosystem positioning |
| [AI Programming Guide](docs/AiProgrammingGuide.md) | Spec-Kit development and acceptance workflow |
| [AGENTS.md](AGENTS.md) | Repository-wide engineering rules and AI coding agent guide |

## Contributing

Issues and Pull Requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md) for guidelines. AI coding agents working in this repository should read [AGENTS.md](AGENTS.md) first.

## License

Licensed under the [Apache License 2.0](LICENSE).

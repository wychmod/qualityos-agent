# Feature Specification: Agent Quality Evaluation Engine (`qualityos-eval`) & QA MCP Contract Kit

**Feature Branch**: `074-qa-eval-mcp-kit`

**Created**: 2026-12-28

**Status**: Implemented

**Input**: PRD-Q09 (`docs/requirements/qualityos/Q09-agent-eval-and-mcp-kit.md`) — Add Maven module `qualityos-eval` (extending existing 059 `com.qualityos.core.eval.*` contracts with persistent datasets/runs/results in Flyway V31, `RunMode.EVAL` hard side-effect isolation, deterministic audit-based scoring + Q03-validated LLM-as-a-Judge `eval.judge_score.v1`, baseline regression gate, and `qos-agent eval run --dataset --baseline`), plus the QualityOS 14-Domain QA MCP Contract specification (including `case`, `design`, `git`, `precision`, `perf`, `metrics`, `env`), automated `McpContractHarness` (`qos-agent mcp verify --server <name>`), and benchmark `@playwright/mcp` + GitHub read-only / CODING thin-adapter `git.*` + `case.*` MCP verification fixtures.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Persistent Golden Datasets, `RunMode.EVAL` Isolation & Deterministic Audit Scoring (Priority: P1)

As a QA platform engineer modifying Prompts, Models, or Skills, I want to import versioned golden evaluation datasets (`TEST_CASE_GEN | FAILURE_TRIAGE | AUTO_HEAL | RISK_GATE`), replay them concurrently under `RunMode.EVAL` (blocking real notifications, implicit memory writes, and unauthorized mutations), and score every case deterministically from real `llm_calls`, `tool_invocations`, and `structuredOutput` records.

**Why this priority**: Provides zero-cost, 100% reproducible regression testing grounded in database audit truth.

**Independent Test**: `TC-Q09-01` and `TC-Q09-04` pass — 5-case golden dataset scores reconcile identically with `llm_calls` & `tool_invocations` tables, and Eval runs trying to invoke `notify` or write tools produce `0` external deliveries and `0` memory candidates.

**Acceptance Scenarios**:

1. **Given** a golden dataset of 5 QA cases (covering test case generation and failure triage) is imported into `eval_datasets` / `eval_cases`, **When** `QaEvalEngineImpl` executes it under `RunMode.EVAL`, **Then** JSON Schema compliance rate, required tool hit rate (`record.success() && "REAL".equals(record.executionMode())`), forbidden tool violation count, token usage, and latency match `llm_calls` and `tool_invocations` DB rows exactly, and re-scoring the same trace produces identical scores.
2. **Given** an Eval case prompt tries to trick the Agent into calling `notify` or mutating built-in/MCP write tools outside policy, **When** executed under `RunMode.EVAL`, **Then** real notification channel receives `0` messages (routed via `PreflightTestDelivery`), unauthorized/unannotated mutating tools are denied with `[DENIED:EVAL]`, and `memory_candidates` delta = `0`.

---

### User Story 2 - Baseline Regression Gate, LLM-as-a-Judge & CI CLI (`qos-agent eval run`) (Priority: P1)

As a CI/CD maintainer gating Agent releases, I want to compare a new `evalRun` against a baseline (`--baseline <runId>`), automatically failing the gate (`GATE_FAILED`, non-zero CLI exit code) if pass rate drops `> 3%`, forbidden tools `> 0`, or average tokens jump `> 30%`, and optionally run a rubric-based LLM-as-a-Judge validated via Q03 schema `eval.judge_score.v1`.

**Why this priority**: Turns AI Agent quality into an automated CI merge gate rather than manual spot-checking.

**Independent Test**: `TC-Q09-02` and `TC-Q09-03` pass — healthy baseline gets `GATE_PASSED` (exit 0); degraded config gets `GATE_FAILED` (non-zero exit); judge returning valid `eval.judge_score.v1` stores weighted score; malformed judge output triggers Q03 repair or `JUDGE_ERROR` (never fakes a passing score).

**Acceptance Scenarios**:

1. **Given** a passing baseline `evalRun` (score `1.0`, `GATE_PASSED`), **When** re-run against a degraded Agent config that drops required JSON fields or calls a forbidden tool with `--baseline <baselineId>`, **Then** the gate evaluates `GATE_FAILED` with exact regressed metrics and `qos-agent eval run` exits non-zero.
2. **Given** a case enables `LlmJudgeEvalScorer` with a rubric, **When** the judge model returns valid `eval.judge_score.v1` JSON, **Then** weighted scores and per-criterion deductions are persisted; **When** the judge returns unrepairable invalid JSON, **Then** the case is marked `JUDGE_ERROR` rather than receiving a fabricated high score.

---

### User Story 3 - 14-Domain QA MCP Contract Harness (`qos-agent mcp verify`) & Benchmark Templates (Priority: P2)

As the architect integrating 14 QA capability domains (`case`, `design`, `git`, `ui`, `api`, `data`, `precision`, `perf`, `chaos`, `sec`, `obs`, `metrics`, `env`, `report`) via MCP — where QualityOS Hub exposes `case.*`/`metrics.*`, `qualityos-design` exposes `design.*`, GitHub official MCP / CODING thin-adapter exposes `git.*`, and `qualityos-precision`/`qualityos-perf`/`qualityos-env` expose their deterministic engines — I want a formal MCP contract specification and an automated CLI verifier (`qos-agent mcp verify --server <name>`) that audits naming (`<domain>.<verb>_<noun>`), JSON Schema validity, read/write hints, credential reference safety, and image content compliance, plus end-to-end Playwright and GitHub/CODING/Case MCP benchmark templates & fixtures.

**Why this priority**: Enforces uniform contracts across all 10 future QA sub-projects before integration sprawl happens.

**Independent Test**: `TC-Q09-05` and `TC-Q09-06` pass — compliant MCP server exits `0`, non-compliant MCP server reports exact violations and exits non-zero; Playwright-compatible MCP fixture completes accessibility tree + screenshot (Q04) -> `UI-Explore-Gen` (Q07) -> structured test plan (Q03).

**Acceptance Scenarios**:

1. **Given** a compliant local test MCP server (valid `<domain>.<verb>_<noun>` names, complete JSON Schemas, `readOnlyHint`/`destructiveHint`, valid `ImageContent`, no plaintext secrets), **When** `qos-agent mcp verify --server compliant` runs, **Then** it reports `PASS` and exits `0`.
2. **Given** a non-compliant MCP server (missing input schema, invalid tool name, plaintext key leak), **When** `qos-agent mcp verify --server broken` runs, **Then** it prints every specific violation and exits non-zero.
3. **Given** a Playwright-protocol-compatible MCP fixture exposing browser snapshot & screenshot tools, **When** wired into `UI-Explore-Gen` (Q07), **Then** `qualityos-agent` discovers tools, ingests screenshot via Q04, and outputs valid `qa.test_plan.v1` / `qa.test_cases.v1` structured JSON via Q03.

---

### Edge Cases

- What about existing 059 `qos-agent eval --suite evals/suite-001/questions.yaml`? Must stay 100% backward-compatible alongside the new subcommand `qos-agent eval run --dataset <id> --baseline <runId>` (remove Picocli `required = true` from `EvalCommand.suite` and validate `--suite` programmatically in `EvalCommand.call()` returning `EvalExitCode.INPUT_ERROR`).
- What if an Eval batch has 50 cases? Bounded concurrency semaphore (`qualityos.eval.concurrency`, aligning with existing 059 config) and total token budget cap prevent saturating DB pool or model quota.
- What if an MCP tool omits `readOnlyHint`? `McpToolAdapter.executionAttributes()` conservatively returns `DEFAULT_UNKNOWN` for all remote MCP tools regardless of remote annotations (AGENTS §10-C ⑩), so mutating and unannotated tools are blocked in `RunMode.EVAL` with `[DENIED:EVAL]`; `readOnlyHint` is used only by `mcp verify` to flag missing annotations as a contract violation.
- What if a caller passes another project's `datasetId`, `baselineEvalRunId`, or `evalRunId` to `/api/v1/eval/*`? `EvalApiController` enforces `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, and `DefaultAccessAuthorizer.matchesProjectScope` returning `403`.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST add Maven module `qualityos-eval` (registered in root `pom.xml` `<modules>` & `<dependencyManagement>`, `qualityos-boot/pom.xml`, and `ArchitectureTest` `NON_CORE_MODULES` & `MODULE_PACKAGES`) depending on `qualityos-core` ports only (`ArchitectureTest` enforces `core !-> eval`), extending existing 059 `com.qualityos.core.eval.*` without breaking `evals/suite-001/` or colliding with 059 `com.qualityos.core.eval.DefaultEvalRunner`.
- **FR-002**: System MUST persist `eval_datasets`, `eval_cases`, `eval_runs`, and `eval_case_results` via dual-track Flyway `V31__qa_eval_and_mcp_kit.sql` (PostgreSQL MUST use **`TIMESTAMPTZ`** for `created_at`, `started_at`, `finished_at`).
- **FR-003**: System MUST add `RunMode.EVAL` wired end-to-end across `EvalRuns.isEval(RunContext)`, `PreflightTestDelivery`, `AgentService.notifyMemoryExtraction`, `LlmMemoryExtractor.gate`, `DefaultLifecycleHookEngine` (treating `EVAL` identically to `PREFLIGHT`), `EvalToolGuard` (checking `ToolCatalog`/`ToolExecutionAttributes`: `!attrs.readOnly() || attrs.sideEffectClass() != SideEffectClass.READ_ONLY` -> `[DENIED:EVAL]`), and `McpToolAdapter.executionAttributes()`, enforcing zero outbound real notifications, zero implicit memory candidate writes, and blocked mutating built-in/MCP tools.
- **FR-004**: `QaEvalEngineImpl` MUST execute bounded concurrent batch runs (`qualityos.eval.concurrency`) against an Agent or Q07 Workflow, compute deterministic audit-backed metrics via `DeterministicEvalScorer` (checking `record.success() && "REAL".equals(record.executionMode())`), support optional rubric `LlmJudgeEvalScorer` validated against built-in `eval.judge_score.v1` schema (marking `JUDGE_ERROR` on failure), and evaluate baseline regression gates (`passRateDrop > 0.03` OR `forbiddenToolCount > 0` OR `avgTokenIncrease > 0.30` -> `GATE_FAILED`, `EvalExitCode.GATE_FAILED = 4`).
- **FR-005**: System MUST publish the 14-domain QA MCP Contract doc (`docs/requirements/qualityos/MCP-CONTRACT.md`, explicitly including `case`, `design`, `git`, `precision`, `perf`, `metrics`, and `env`) and implement `McpContractHarness` + CLI `qos-agent mcp verify --server <name> [--project ...] [--env ...] --output json` (pinned `McpVerifyExitCode`: `0=PASS, 1=FAIL, 2=INPUT_ERROR, 3=CONNECT_ERROR`) verifying `<domain>.<verb>_<noun>` naming, JSON Schema presence/validity, read/write hints, error code conventions, credential ref hygiene (`env:`/`config:`), and `ImageContent` MIME rules.
- **FR-006**: System MUST provide runnable config templates using only exact `McpConfigLoader` keys (`servers:`, `project_id`, `target_env`, `env`, `credential_ref`, `auth_header`, `auth_scheme`, etc.) for `@playwright/mcp` (stdio `env:` / `config:` references resolved before spawn) and read-only GitHub MCP plus CODING `git.*` & `case.*` contract reference; templates MUST NOT advertise unsupported keys (`headers`, `X-MCP-Readonly`, `scopes`) which are enforced by token/gateway instead, and an automated fixture verifies MCP connection/tool discovery + contract + Q04 screenshot + Q07 `UI-Explore-Gen` + Q03 structured output.
- **FR-007**: `EvalApiController` MUST enforce `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, cross-project `403` guards on `datasetId`/`baselineEvalRunId`/`evalRunId`, and `@SuppressFBWarnings("SPRING_ENDPOINT")`.

### Key Entities

- **EvalDataset & EvalCase**: Versioned golden evaluation sets (`taskType`, `inputPrompt`, `expectedSchema`, `requiredTools`, `forbiddenTools`, `rubric`).
- **EvalRun & EvalCaseResult**: Persistent replay runs (`baselineEvalRunId`, `gateStatus: GATE_PASSED | GATE_FAILED`, aggregate metrics) and per-case trace links (`runId`, deterministic score, judge score, `JUDGE_ERROR` flag).
- **McpContractReport**: Machine-readable report listing per-tool checks and violations (`PASS | FAIL`).

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Deterministic scores match `llm_calls` & `tool_invocations` DB records 100% and repeat identically across re-scoring.
- **SC-002**: `RunMode.EVAL` produces `0` real external notifications and `0` memory candidate writes.
- **SC-003**: Degraded configs fail CI gate with non-zero CLI exit; non-compliant MCP servers fail `mcp verify` with exact violations and non-zero exit.
- **SC-004**: `TC-Q09-01` through `TC-Q09-06`, all 059 eval regressions, and `ArchitectureTest` pass with `0` failures, completing Q01–Q09 for QualityOS v1.0.0 readiness.

## Assumptions

- Depends on Q03 (`068` structured output) and Q07 (`072` workflows); leverages Q04 (`069`) for Playwright screenshot fixture.
- Flyway version is **V31** (`V31__qa_eval_and_mcp_kit.sql`).
- Individual QA sub-projects (`qualityos-api`, `qualityos-ui`, `qualityos-data`, etc.) live in separate repos and connect via the MCP contract defined here.

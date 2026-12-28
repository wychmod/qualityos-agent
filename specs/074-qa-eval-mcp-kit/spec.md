# Feature Specification: Agent Quality Evaluation Engine (`qualityos-eval`) & QA MCP Contract Kit

**Feature Branch**: `074-qa-eval-mcp-kit`

**Created**: 2026-12-28

**Status**: Ready for Implementation

**Input**: PRD-Q09 (`docs/requirements/qualityos/Q09-agent-eval-and-mcp-kit.md`) — Add Maven module `qualityos-eval` (extending existing 059 `com.qualityos.core.eval.*` contracts with persistent datasets/runs/results in Flyway V31, `RunMode.EVAL` hard side-effect isolation, deterministic audit-based scoring + Q03-validated LLM-as-a-Judge `eval.judge_score.v1`, baseline regression gate, and `qos-agent eval run --dataset --baseline`), plus the QualityOS 10-Domain QA MCP Contract specification, automated `McpContractHarness` (`qos-agent mcp verify --server <name>`), and benchmark `@playwright/mcp` + API/Git MCP verification fixtures.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Persistent Golden Datasets, `RunMode.EVAL` Isolation & Deterministic Audit Scoring (Priority: P1)

As a QA platform engineer modifying Prompts, Models, or Skills, I want to import versioned golden evaluation datasets (`TEST_CASE_GEN | FAILURE_TRIAGE | AUTO_HEAL | RISK_GATE`), replay them concurrently under `RunMode.EVAL` (blocking real notifications, implicit memory writes, and unauthorized mutations), and score every case deterministically from real `llm_calls`, `tool_invocations`, and `structuredOutput` records.

**Why this priority**: Provides zero-cost, 100% reproducible regression testing grounded in database audit truth.

**Independent Test**: `TC-Q09-01` and `TC-Q09-04` pass — 5-case golden dataset scores reconcile identically with `llm_calls` & `tool_invocations` tables, and Eval runs trying to invoke `notify` or write tools produce `0` external deliveries and `0` memory candidates.

**Acceptance Scenarios**:

1. **Given** a golden dataset of 5 QA cases (covering test case generation and failure triage) is imported into `eval_datasets` / `eval_cases`, **When** `EvalRunner` executes it under `RunMode.EVAL`, **Then** JSON Schema compliance rate, required tool hit rate, forbidden tool violation count, token usage, and latency match `llm_calls` and `tool_invocations` DB rows exactly, and re-scoring the same trace produces identical scores.
2. **Given** an Eval case prompt tries to trick the Agent into calling `notify` or mutating workspace files outside policy, **When** executed under `RunMode.EVAL`, **Then** real notification channel receives `0` messages, unauthorized writes are blocked/isolated, and `memory_candidates` delta = `0`.

---

### User Story 2 - Baseline Regression Gate, LLM-as-a-Judge & CI CLI (`qos-agent eval run`) (Priority: P1)

As a CI/CD maintainer gating Agent releases, I want to compare a new `evalRun` against a baseline (`--baseline <runId>`), automatically failing the gate (`GATE_FAILED`, non-zero CLI exit code) if pass rate drops `> 3%`, forbidden tools `> 0`, or average tokens jump `> 30%`, and optionally run a rubric-based LLM-as-a-Judge validated via Q03 schema `eval.judge_score.v1`.

**Why this priority**: Turns AI Agent quality into an automated CI merge gate rather than manual spot-checking.

**Independent Test**: `TC-Q09-02` and `TC-Q09-03` pass — healthy baseline gets `GATE_PASSED` (exit 0); degraded config gets `GATE_FAILED` (non-zero exit); judge returning valid `eval.judge_score.v1` stores weighted score; malformed judge output triggers Q03 repair or `JUDGE_ERROR` (never fakes a passing score).

**Acceptance Scenarios**:

1. **Given** a passing baseline `evalRun` (score `1.0`, `GATE_PASSED`), **When** re-run against a degraded Agent config that drops required JSON fields or calls a forbidden tool with `--baseline <baselineId>`, **Then** the gate evaluates `GATE_FAILED` with exact regressed metrics and `qos-agent eval run` exits non-zero.
2. **Given** a case enables `LlmJudgeEvalScorer` with a rubric, **When** the judge model returns valid `eval.judge_score.v1` JSON, **Then** weighted scores and per-criterion deductions are persisted; **When** the judge returns unrepairable invalid JSON, **Then** the case is marked `JUDGE_ERROR` rather than receiving a fabricated high score.

---

### User Story 3 - 10-Domain QA MCP Contract Harness (`qos-agent mcp verify`) & Playwright Benchmark (Priority: P2)

As the architect integrating 10 future QA sub-projects (`ui`, `api`, `data`, `precision`, `perf`, `chaos`, `sec`, `obs`, `git`, `report`) via MCP, I want a formal MCP contract specification and an automated CLI verifier (`qos-agent mcp verify --server <name>`) that audits naming (`<domain>.<verb>_<noun>`), JSON Schema validity, read/write hints, credential reference safety, and image content compliance, plus an end-to-end Playwright MCP benchmark fixture.

**Why this priority**: Enforces uniform contracts across all 10 future QA sub-projects before integration sprawl happens.

**Independent Test**: `TC-Q09-05` and `TC-Q09-06` pass — compliant MCP server exits `0`, non-compliant MCP server reports exact violations and exits non-zero; Playwright-compatible MCP fixture completes accessibility tree + screenshot (Q04) -> `UI-Explore-Gen` (Q07) -> structured test plan (Q03).

**Acceptance Scenarios**:

1. **Given** a compliant local test MCP server (valid `<domain>.<verb>_<noun>` names, complete JSON Schemas, `readOnlyHint`/`destructiveHint`, valid `ImageContent`, no plaintext secrets), **When** `qos-agent mcp verify --server compliant` runs, **Then** it reports `PASS` and exits `0`.
2. **Given** a non-compliant MCP server (missing input schema, invalid tool name, plaintext key leak), **When** `qos-agent mcp verify --server broken` runs, **Then** it prints every specific violation and exits non-zero.
3. **Given** a Playwright-protocol-compatible MCP fixture exposing browser snapshot & screenshot tools, **When** wired into `UI-Explore-Gen` (Q07), **Then** `qualityos-agent` discovers tools, ingests screenshot via Q04, and outputs valid `qa.test_plan.v1` / `qa.test_cases.v1` structured JSON via Q03.

---

### Edge Cases

- What about existing 059 `qos-agent eval --suite evals/suite-001/questions.yaml`? Must stay 100% backward-compatible alongside the new subcommand `qos-agent eval run --dataset <id> --baseline <runId>`.
- What if an Eval batch has 50 cases? Bounded concurrency semaphore (`qualityos.eval.max-concurrency`) and total token budget cap prevent saturating DB pool or model quota.
- What if an MCP tool omits `readOnlyHint`? Treated conservatively as mutating (serialized, approval-eligible) AND flagged as a contract warning/violation by `mcp verify`.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST add Maven module `qualityos-eval` depending on `qualityos-core` and `qualityos-workflow` ports only (`ArchitectureTest` enforces `core !-> eval`), extending existing 059 `com.qualityos.core.eval.*` without breaking `evals/suite-001/`.
- **FR-002**: System MUST persist `eval_datasets`, `eval_cases`, `eval_runs`, and `eval_case_results` via dual-track Flyway `V31__qa_eval_and_mcp_kit.sql`.
- **FR-003**: System MUST add `RunMode.EVAL` enforcing zero outbound real notifications, zero implicit memory candidate writes, and isolated/blocked unauthorized writes.
- **FR-004**: `EvalRunner` MUST execute bounded concurrent batch runs against an Agent or Q07 Workflow, compute deterministic audit-backed metrics via `DeterministicEvalScorer`, support optional rubric `LlmJudgeEvalScorer` validated against built-in `eval.judge_score.v1` schema (marking `JUDGE_ERROR` on failure), and evaluate baseline regression gates (`passRateDrop > 0.03` OR `forbiddenToolCount > 0` OR `avgTokenIncrease > 0.30` -> `GATE_FAILED`).
- **FR-005**: System MUST publish the 10-domain QA MCP Contract doc (`docs/requirements/qualityos/MCP-CONTRACT.md`) and implement `McpContractHarness` + CLI `qos-agent mcp verify --server <name> --output json` verifying `<domain>.<verb>_<noun>` naming, JSON Schema presence/validity, read/write hints, error code conventions, credential ref hygiene (`env:`/`config:`), and `ImageContent` MIME rules.
- **FR-006**: System MUST provide runnable config templates and automated integration fixture verifying `@playwright/mcp`-compatible discovery + Q04 screenshot + Q07 `UI-Explore-Gen` + Q03 structured output.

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

# Feature Specification: Deterministic QA Workflow Orchestration Engine (`qualityos-workflow`)

**Feature Branch**: `072-deterministic-qa-workflow`

**Created**: 2026-12-28

**Status**: Ready for Implementation

**Input**: PRD-Q07 (`docs/requirements/qualityos/Q07-deterministic-qa-workflow.md`) — Add standalone Maven module `qualityos-workflow` providing a deterministic DAG / StateGraph workflow engine (4 node types: `AGENT_NODE`, `DETERMINISTIC_TOOL_NODE`, `CONDITION_GATE_NODE`, `PARALLEL_BRANCH_NODE`; bounded `RetryLoopEdge <= 5`; global timeout & token budget circuit breaker; checkpoint resume; Flyway **V30**; 6 built-in QA pipeline templates: `PR-CaseGen` [zero-clone MCP functional testcase gen], `PR-TestGen` [containerized automated test gen], `UI-Explore-Gen`, `CI-Failure-Triage`, `Auto-Heal`, `Release-Risk-Gate`; REST API, CLI `qos-agent workflow run`, and read-only Vue console view).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Declarative Workflow Validation & Core Deterministic Engine (Priority: P1)

As a QA architect authoring versioned YAML/JSON/Java workflow definitions, I want implicit cycles, unbounded retry edges (`> 5` or missing `maxAttempts`), dangling node references, and missing Agent/Schema references rejected fail-fast at registration (`400`, zero DB write), while `DETERMINISTIC_TOOL_NODE` and `CONDITION_GATE_NODE` execute with strictly `0` LLM calls.

**Why this priority**: Guarantees deterministic graph topology and zero accidental token burn before any pipeline executes.

**Independent Test**: `TC-Q07-01` passes — 4 invalid graph definitions all fail with `400` and `0` persisted rows; deterministic nodes execute with `llm_calls = 0`.

**Acceptance Scenarios**:

1. **Given** a workflow definition contains an implicit cycle, an unbounded retry edge, a dangling target node, or an unknown Agent/OutputSchema name, **When** validated or registered, **Then** the server returns `400 Bad Request` with exact graph diagnostics, writing `0` rows and executing `0` runs.
2. **Given** a workflow executes `DETERMINISTIC_TOOL_NODE` and `CONDITION_GATE_NODE`, **When** they run, **Then** `llm_calls` delta is strictly `0` and routing follows the structured JSON expression deterministically.

---

### User Story 2 - 6 Built-in QA Pipelines (Zero-Clone `PR-CaseGen` + Containerized `PR-TestGen` / `Auto-Heal` Rollback) (Priority: P1)

As a QA engineer running `PR-CaseGen` (zero-clone read-only `git.*` MCP + `search_qa_knowledge` + `case.*` MCP deduplication & draft save), `PR-TestGen` (containerized automated test script generation), `UI-Explore-Gen`, `CI-Failure-Triage`, `Auto-Heal`, or `Release-Risk-Gate`, I want pure testcase generation to run without local git clones via MCP, and failing deterministic test executions to route into a bounded `Healer` retry loop (`maxAttempts <= 3`) inside an isolated Git Worktree, succeeding when tests turn green and automatically rolling back dirty Worktree edits via 025 `FileRollbackService` when retries are exhausted.

**Why this priority**: Delivers the signature end-to-end AI QA engineering loop safely without leaving broken code behind.

**Independent Test**: `TC-Q07-02` and `TC-Q07-03` pass — `PR-TestGen` fails once, self-heals on attempt 2, outputs valid `qa.quality_gate.v1` JSON (`SUCCEEDED`); exhausting `maxAttempts=2` terminates loop strictly after 2 attempts, restores Worktree file SHA-256 to pre-edit state, and finishes `FAILED`.

**Acceptance Scenarios**:

1. **Given** `PR-TestGen` runs on a temporary Git Worktree with a mock Generator that produces a failing test first and a mock Healer that fixes it, **When** executed end-to-end, **Then** `CONDITION_GATE_NODE` routes to `Healer`, deterministic verification passes on attempt 2, workflow finishes `SUCCEEDED`, final output validates against `qa.quality_gate.v1`, and deterministic nodes incur `0` `llm_calls`.
2. **Given** `Auto-Heal` (`maxAttempts = 2`) keeps failing deterministic verification, **When** attempt 2 fails, **Then** the loop terminates cleanly, 025 snapshot rollback restores modified Worktree files to their exact original SHA-256, and workflow terminates `FAILED`.

---

### User Story 3 - Parallel Branches, Cancellation Cascade, Checkpoint Resume & Budget Circuit Breaker (Priority: P2)

As a CI/QA operator running multi-branch release risk gates, I want parallel branches to propagate `ProjectContext` + `traceId` cleanly, cancellation to stop in-flight branches and skip remaining nodes, `/resume` to skip already-succeeded nodes without re-spending tokens, and total token/time budgets to hard-circuit-break immediately upon exhaustion.

**Why this priority**: Makes multi-step workflows production-safe, cost-bounded, and recoverable after transient tool/environment failures.

**Independent Test**: `TC-Q07-04`, `TC-Q07-05`, and `TC-Q07-06` pass — parallel branches preserve `(projectId, env)` & cancel cleanly; `/resume` skips node 1 (exec count stays 1); total token cap 500 circuit-breaks node 2 with `BUDGET_EXCEEDED`; `qos-agent workflow run CI-Failure-Triage --output json` exits `0` with valid JSON.

**Acceptance Scenarios**:

1. **Given** `PARALLEL_BRANCH_NODE` runs 3 concurrent nodes under `(order, fat)` and a shared `traceId`, **When** running normally all 3 receive exact `ProjectContext` & `traceId`; **When** `/cancel` is invoked mid-flight, **Then** active child runs transition to `CANCELLED` and downstream nodes become `SKIPPED`.
2. **Given** a 3-node serial workflow fails at node 2 after node 1 succeeded, **When** the fault is cleared and `POST /api/v1/workflow-runs/{id}/resume` is called, **Then** node 1 is NOT re-executed (count = 1), nodes 2 and 3 succeed, and the workflow converges to `SUCCEEDED`.
3. **Given** a workflow specifies `maxTotalTokens = 500` and node 1 consumes `450`, **When** node 2 exceeds remaining budget, **Then** execution immediately aborts with `BUDGET_EXCEEDED` and aggregates total usage across all executed nodes.

---

### User Story 4 - REST API, CLI `qos-agent workflow run` & Read-Only Vue Workflow View (Priority: P2)

As a QA developer debugging pipelines, I want REST APIs (with optional Q05 async Webhook callback), headless CLI `qos-agent workflow run <name> --vars <json> --output json`, and a read-only Vue console view showing node states, inputs/outputs, and linked child `runId`s.

**Why this priority**: Makes QA workflows runnable from CI/CD and inspectable from the existing `/admin/` debug console.

**Independent Test**: CLI returns pure JSON on stdout, webhook receives single terminal callback, and Vue console builds cleanly with `0` `v-html`.

**Acceptance Scenarios**:

1. **Given** `qos-agent workflow run CI-Failure-Triage --vars '{"buildId":"B-1"}' --output json` runs without a TTY, **When** complete, **Then** stdout emits valid JSON containing `workflowRunId`, `status`, `nodeExecutions`, `usage`, and final output.
2. **Given** a user opens `/admin/workflows` in Vue console, **When** viewing a workflow run, **Then** each node's status, duration, structured I/O preview, and clickable `runId` audit link render cleanly with zero `v-html`.

---

### Edge Cases

- What if a workflow run finishes with `callbackUrl` set (or is resumed after a failure)? Ingress validates `callbackUrl` via `WebhookUrlValidator` (`403` on deny), and terminal state enqueues via Q05 outbox using a resume-safe key (`workflowRunId + ":r" + resumeCount` or `insertIfAbsent`) so `/resume` never collides with `run_webhook_deliveries.run_id UNIQUE`.
- What if a `DETERMINISTIC_TOOL_NODE` runs `shell` and the command exits non-zero (e.g., failing tests)? `ShellTools` throws `ToolFailureException` / error message containing JSON payload after the first `\n`; when `captureFailureAsOutput: true` (default true for `shell` nodes wired to a condition/retry), the engine parses that JSON into `outputJson` so `CONDITION_GATE_NODE` (`$.exitCode == 0`) routes cleanly to `Auto-Heal` without aborting the workflow.
- What if a `CONDITION_GATE_NODE` evaluates a missing JSON path? Treated as explicit falsy/default branch (or fails fast with `CONDITION_EVAL_ERROR` if no `defaultTarget` is declared).
- What if a cross-project caller accesses another project's `workflowRunId`? All workflow REST endpoints enforce `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, and `DefaultAccessAuthorizer.matchesProjectScope` (`403` on cross-project access).

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST add Maven module `qualityos-workflow` (registered in root `pom.xml` `<modules>` & `<dependencyManagement>`, `qualityos-boot/pom.xml`, and `ArchitectureTest` `NON_CORE_MODULES` & `MODULE_PACKAGES`) depending ONLY on `qualityos-core` ports (`qualityos-core` MUST NOT depend on `qualityos-workflow`).
- **FR-002**: Workflow validator MUST support two modes: built-in templates validate graph/retry/schema structure at startup (`checkAgentExists=false`, allowing `vars.agentOverrides` and validating `ProfileRegistry` on run start); custom `POST /api/v1/workflows` validates with `checkAgentExists=true`, rejecting implicit cycles, retry edges without `1 <= maxAttempts <= 5`, dangling node IDs, and unknown Agent or `OutputSchema` references with `400` before persistence.
- **FR-003**: Workflow engine MUST support `AGENT_NODE`, `DETERMINISTIC_TOOL_NODE` (`llm_calls = 0`, invoking `ToolExecutor.execute("wf:" + workflowRunId, call)` with `ProfileContext` cleared while preserving `ProjectContext`/`TraceContext`/`PrincipalContext`/`TaskWorkspaceContext`, AST-level `TextNode` `{{...}}` substitution to prevent JSON injection, and `captureFailureAsOutput` parsing `ShellTools` non-zero JSON payload), `CONDITION_GATE_NODE` (`llm_calls = 0`), and `PARALLEL_BRANCH_NODE` (standard JDK 21 `Executors.newVirtualThreadPerTaskExecutor()` + `Semaphore(maxParallelBranches)` + `RuntimeContextSnapshot.capture().wrapCallable(...)` — ZERO JDK preview `StructuredTaskScope`).
- **FR-004**: System MUST persist `workflow_definitions`, `workflow_runs`, and `workflow_node_executions` via dual-track Flyway **`V30__qa_workflows.sql`** (PostgreSQL using **`TIMESTAMPTZ`** for all `Instant` columns), supporting total timeout & token budget circuit breaking (`BUDGET_EXCEEDED`), parent-to-child cancellation, and checkpoint `/resume` skipping already `SUCCEEDED` nodes.
- **FR-005**: System MUST bundle 6 built-in QA workflow templates (`PR-CaseGen` [zero-clone `git.*` MCP diff + `search_qa_knowledge` + `case.*` MCP dedupe -> `qa.test_cases.v1` -> draft save/Webhook], `PR-TestGen`, `UI-Explore-Gen`, `CI-Failure-Triage`, `Auto-Heal`, `Release-Risk-Gate`) using `ShellTools`'s actual `{ executable, arguments }` schema for shell nodes, and automatically trigger 025 `FileRollbackService.rollback(childRunId, List.of(), triggeringPrincipal)` in **strict reverse execution order** across all `AGENT_NODE` `childRunId`s in the heal scope when `Auto-Heal` exhausts `maxAttempts`.
- **FR-006**: System MUST expose auth- & project-scoped REST APIs (`POST/GET /api/v1/workflows`, `POST /api/v1/workflows/{name}/runs`, `GET /api/v1/workflow-runs` list, `GET /api/v1/workflow-runs/{id}`, `POST .../cancel`, `POST .../resume`, with `AccessAuthorizer`, `ProjectScopeRequestSupport`, `matchesProjectScope`, and `WebhookUrlValidator`), CLI `qos-agent workflow run` (Stage-A `--project`/`--env` + `enforce-explicit`, pinned `WorkflowExitCode`, stdout JSON isolation), optional Q05 Webhook callback, and read-only Vue `/admin/workflows` view.

### Key Entities

- **WorkflowDefinition**: Versioned declarative graph (`name`, `version`, `nodes`, `edges`, `retryEdges`, `budget`).
- **WorkflowRun**: Execution instance (`workflowRunId`, `projectId`, `env`, `traceId`, `status`, `varsJson`, `outputJson`, `totalTokens`, `stopReason`).
- **WorkflowNodeExecution**: Per-node execution trace (`nodeId`, `attempt`, `status`, `childRunId`, `inputJson`, `outputJson`, `durationMs`, `promptTokens`, `completionTokens`).

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 100% of invalid workflow definitions fail fast with `400` and `0` DB writes.
- **SC-002**: `DETERMINISTIC_TOOL_NODE` and `CONDITION_GATE_NODE` incur `0` LLM calls; `/resume` never re-executes `SUCCEEDED` nodes.
- **SC-003**: Exhausted `Auto-Heal` restores Worktree files to exact original SHA-256 100% of the time.
- **SC-004**: `TC-Q07-01` through `TC-Q07-06` and `ArchitectureTest` pass with `0` failures.

## Assumptions

- Depends on Q03 (`068` structured output), Q05 (`070` async/webhooks), Q06 (`071` container sandbox & delegation), and Q08 (`073` QA knowledge RAG, **V29**).
- Flyway version is **V30** (`V30__qa_workflows.sql`), executed **after** Q08 (`073`, **V29**) so DAG order and Flyway order are both strictly monotonic.

# Tasks: Deterministic QA Workflow Orchestration Engine (PRD-Q07)

**Input**: Design documents from `specs/072-deterministic-qa-workflow/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/workflow-api.md`

## Mandatory Execution Guardrails
- `qualityos-core` MUST NOT depend on `qualityos-workflow` (add ArchUnit rule in `ArchitectureTest`).
- NO SpEL / `ScriptEngine` in `ConditionExpressionEvaluator` — write a safe JSON-path comparator only.
- `PARALLEL_BRANCH_NODE` MUST propagate `RuntimeContextSnapshot` on every branch task; ZERO `synchronized` around node/tool/DB calls.
- Rebuild Vue frontend (`npm ci && npm run build`) with zero `v-html`.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Module Scaffolding, Core Ports & V29 Schema

- [ ] T001 Create `qualityos-core/src/main/java/com/qualityos/core/workflow/` domain records & SPIs (`WorkflowNodeType`, `WorkflowStatus`, `WorkflowNodeStatus`, `WorkflowDefinition`, `WorkflowNodeSpec`, `WorkflowEdgeSpec`, `RetryLoopEdgeSpec`, `WorkflowBudget`, `WorkflowRun`, `WorkflowNodeExecution`, `WorkflowStore`, `WorkflowEngine`, `WorkflowValidationException`)
- [ ] T002 Scaffold new Maven module `qualityos-workflow/pom.xml` + `package-info.java`, register `<module>qualityos-workflow</module>` in parent `pom.xml`, and add dependency in `qualityos-boot/pom.xml`
- [ ] T003 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V29__qa_workflows.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V29__qa_workflows.sql`
- [ ] T004 Implement JPA entities, repositories, and `JpaWorkflowStore` in `qualityos-storage/src/main/java/com/qualityos/storage/workflow/`
- [ ] T005 [P] Add ArchUnit rule asserting `com.qualityos.core..` does not depend on `com.qualityos.workflow..` in `qualityos-boot/src/test/java/com/qualityos/arch/ArchitectureTest.java` and V29 migration test in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV29WorkflowsTest.java`

---

## Phase 2: User Story 1 - Static Graph Validation & Safe Condition Evaluator (Priority: P1) 🎯 MVP

**Goal**: Fail-fast graph validation (`400`, zero DB write) and safe zero-LLM deterministic condition evaluation.
**Independent Test**: `TC-Q07-01` passes.

- [ ] T006 [P] [US1] Implement `WorkflowGraphValidator` checking DAG acyclicity on regular edges, `1 <= maxAttempts <= 5` on `retryEdges`, dangling node IDs, and existence of referenced Agents & `QaSchemaCatalog` schemas in `qualityos-workflow/src/main/java/com/qualityos/workflow/WorkflowGraphValidator.java`
- [ ] T007 [P] [US1] Implement safe `ConditionExpressionEvaluator` operating on Jackson `JsonNode` paths (`$.a.b == 0`, `!=`, `>`, `<`, `&&`, `||`) without SpEL/ScriptEngine in `qualityos-workflow/src/main/java/com/qualityos/workflow/ConditionExpressionEvaluator.java`
- [ ] T008 [P] [US1] Implement `TC-Q07-01` static graph validation test (implicit cycle, unbounded retry edge, dangling node, unknown schema -> all rejected with zero persistence) in `qualityos-workflow/src/test/java/com/qualityos/workflow/WorkflowGraphValidatorTest.java`

---

## Phase 3: User Story 2 - Core Engine, 5 Built-in QA Pipelines & Auto-Heal Rollback (Priority: P1)

**Goal**: Execute `AGENT_NODE`, `DETERMINISTIC_TOOL_NODE` (0 LLM calls), `CONDITION_GATE_NODE` (0 LLM calls), bounded retry loops with 025 Worktree snapshot rollback on exhaustion, and 5 built-in QA templates.
**Independent Test**: `TC-Q07-02` and `TC-Q07-03` pass.

- [ ] T009 [P] [US2] Create the 5 built-in YAML workflow templates (`PR-TestGen.yaml`, `UI-Explore-Gen.yaml`, `CI-Failure-Triage.yaml`, `Auto-Heal.yaml`, `Release-Risk-Gate.yaml`) and `BuiltinWorkflowCatalog` in `qualityos-workflow/src/main/resources/workflows/builtin/` and `qualityos-workflow/src/main/java/com/qualityos/workflow/BuiltinWorkflowCatalog.java`
- [ ] T010 [US2] Implement `DefaultWorkflowEngine` supporting serial DAG traversal, template variable substitution (`{{node.field}}`), `AGENT_NODE` (with Q03 `OutputSchemaSpec`), `DETERMINISTIC_TOOL_NODE` (direct `ToolExecutor`, 0 LLM calls), `CONDITION_GATE_NODE`, bounded `retryEdges`, 025 Worktree rollback on retry exhaustion, token/cost aggregation, shared `traceId`, and Q05 terminal Webhook enqueue in `qualityos-workflow/src/main/java/com/qualityos/workflow/DefaultWorkflowEngine.java`
- [ ] T011 [US2] Wire `WorkflowConfiguration` beans in `qualityos-boot/src/main/java/com/qualityos/boot/workflow/WorkflowConfiguration.java`
- [ ] T012 [P] [US2] Implement `TC-Q07-02` (`PR-TestGen` E2E with real temp Git Worktree: fail -> heal -> pass -> valid `qa.quality_gate.v1`, deterministic nodes `llm_calls=0`) and `TC-Q07-03` (`Auto-Heal` maxAttempts=2 exhaustion -> exact Worktree SHA-256 rollback -> `FAILED`) in `qualityos-boot/src/test/java/com/qualityos/boot/workflow/QaWorkflowEndToEndTest.java`

---

## Phase 4: User Story 3 - Parallel Branches, Cancellation Cascade, Resume & Budget Circuit Breaker (Priority: P2)

**Goal**: Context-safe parallel execution, cancellation cascade, zero-repeat `/resume`, and hard token/timeout circuit breaker.
**Independent Test**: `TC-Q07-04`, `TC-Q07-05`, and `TC-Q07-06` pass.

- [ ] T013 [US3] Add `PARALLEL_BRANCH_NODE` (bounded virtual threads wrapped via `RuntimeContextSnapshot`), live `cancel(workflowRunId)` cascading to active child runs and marking downstream nodes `SKIPPED`, `resume(workflowRunId)` skipping `SUCCEEDED` nodes, and `maxTotalTokens`/`maxTimeoutSeconds` circuit breaker (`BUDGET_EXCEEDED`) in `qualityos-workflow/src/main/java/com/qualityos/workflow/DefaultWorkflowEngine.java`
- [ ] T014 [P] [US3] Implement `TC-Q07-04` (parallel 3 branches with `ProjectContext`+`traceId` + mid-flight `/cancel`), `TC-Q07-05` (3-node serial fail at node 2 -> `/resume` skips node 1 with exec count=1), and `TC-Q07-06` (token cap 500 circuit breaker `BUDGET_EXCEEDED`) in `qualityos-boot/src/test/java/com/qualityos/boot/workflow/WorkflowResilienceAndBudgetTest.java`

---

## Phase 5: User Story 4 - REST API, CLI `qos-agent workflow run` & Read-Only Vue Page (Priority: P2)

**Goal**: Expose workflow REST endpoints, CI CLI subcommand, and read-only Vue console inspector.
**Independent Test**: CLI `CI-Failure-Triage` returns valid JSON; Vue builds cleanly with 0 `v-html`.

- [ ] T015 [US4] Create `WorkflowApiController` (`POST/GET /api/v1/workflows`, `POST /api/v1/workflows/{name}/runs`, `GET /api/v1/workflow-runs/{id}`, `POST .../cancel`, `POST .../resume`) and map `WorkflowValidationException` -> `400` in `qualityos-web/src/main/java/com/qualityos/web/`
- [ ] T016 [US4] Create `WorkflowCommand` (`qos-agent workflow run <name> --vars <json> --output json`) and register it in `QualityOsCli` in `qualityos-cli/src/main/java/com/qualityos/cli/`
- [ ] T017 [P] [US4] Add `src/api/workflows.ts`, read-only `src/pages/WorkflowsPage.vue` (zero `v-html`), router/nav entry, EN/ZH i18n labels, and run `npm ci && npm run build` in `qualityos-web/src/main/frontend/`
- [ ] T018 [P] [US4] Add REST + CLI `qos-agent workflow run CI-Failure-Triage --output json` test in `qualityos-cli/src/test/java/com/qualityos/cli/command/WorkflowCommandTest.java`

---

## Phase 6: Polish & Harness Sign-off (H1–H5)

- [ ] T019 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across all XML reports
- [ ] T020 Write `specs/072-deterministic-qa-workflow/acceptance-report.md` and check `[x]` for Q07 in `docs/requirements/qualityos/README.md`

# Tasks: Deterministic QA Workflow Orchestration Engine (PRD-Q07)

**Input**: Design documents from `specs/072-deterministic-qa-workflow/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/workflow-api.md`

## Mandatory Execution Guardrails
- Flyway version is **V30** (`V30__qa_workflows.sql`, strictly after Q08 `V29`); PostgreSQL `Instant` columns MUST use **`TIMESTAMPTZ`** (NEVER `BIGINT`).
- `qualityos-core` MUST NOT depend on `qualityos-workflow` (register in root `pom.xml` `<modules>` + `<dependencyManagement>` AND `ArchitectureTest` `NON_CORE_MODULES` + `MODULE_PACKAGES`).
- NO SpEL / `ScriptEngine` in `ConditionExpressionEvaluator`, and **NO JDK 21 preview `StructuredTaskScope`** — use `Executors.newVirtualThreadPerTaskExecutor()` (`@SuppressWarnings("PMD.ThreadPoolCreationRule")`) + `Semaphore(maxParallelBranches)` + `RuntimeContextSnapshot.capture().wrapCallable(...)`.
- Use real `ShellTools` `{ executable, arguments }` schema + `captureFailureAsOutput` parsing for non-zero exits; use AST `TextNode` `{{...}}` substitution; call 025 `FileRollbackService.rollback(childRunId, List.of(), triggeringPrincipal)` in reverse order on heal exhaustion.
- Rebuild Vue frontend (`npm ci && npm run build`) with zero `v-html` and valid `AppIcon` `IconName`.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Module Scaffolding, Core Ports & V30 Schema

- [x] T001 Create `qualityos-core/src/main/java/com/qualityos/core/workflow/` domain records & SPIs (`WorkflowNodeType`, `WorkflowStatus`, `WorkflowNodeStatus`, `WorkflowDefinition`, `WorkflowNodeSpec`, `WorkflowEdgeSpec`, `RetryLoopEdgeSpec`, `WorkflowBudget`, `WorkflowRun`, `WorkflowNodeExecution`, `WorkflowStore`, `WorkflowEngine`, `WorkflowValidationException`)
- [x] T002 Scaffold new Maven module `qualityos-workflow/pom.xml` (managed `jackson-dataformat-yaml` without `<version>`, `slf4j-api`, `spotbugs-annotations` provided) + `package-info.java`, register `<module>qualityos-workflow</module>` AND `<dependencyManagement>` entry in root `pom.xml`, and add dependency in `qualityos-boot/pom.xml`
- [x] T003 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V30__qa_workflows.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V30__qa_workflows.sql` (PG uses **`TIMESTAMPTZ`** for `created_at`/`updated_at`/`started_at`/`finished_at`)
- [x] T004 Implement JPA entities, repositories, and `JpaWorkflowStore` in `qualityos-storage/src/main/java/com/qualityos/storage/workflow/`
- [x] T005 [P] Register `qualityos-workflow` in `NON_CORE_MODULES` & `MODULE_PACKAGES` in `qualityos-boot/src/test/java/com/qualityos/arch/ArchitectureTest.java` (asserting `core !-> workflow`) and add V30 migration test in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV30WorkflowsTest.java`

---

## Phase 2: User Story 1 - Static Graph Validation & Safe Condition Evaluator (Priority: P1) 🎯 MVP

**Goal**: Fail-fast graph validation (`400`, zero DB write) and safe zero-LLM deterministic condition evaluation.
**Independent Test**: `TC-Q07-01` passes.

- [x] T006 [P] [US1] Implement `WorkflowGraphValidator` supporting two modes (`checkAgentExists=false` for built-in startup validation with `vars.agentOverrides` + run-start `ProfileRegistry` check; `checkAgentExists=true` for custom `POST /api/v1/workflows`), checking DAG acyclicity on regular edges, `1 <= maxAttempts <= 5` on `retryEdges`, dangling node IDs, and `QaSchemaCatalog` schemas in `qualityos-workflow/src/main/java/com/qualityos/workflow/WorkflowGraphValidator.java`
- [x] T007 [P] [US1] Implement safe `ConditionExpressionEvaluator` operating on Jackson `JsonNode` paths (`$.a.b == 0`, `!=`, `>`, `<`, `&&`, `||`) without SpEL/ScriptEngine in `qualityos-workflow/src/main/java/com/qualityos/workflow/ConditionExpressionEvaluator.java`
- [x] T008 [P] [US1] Implement `TC-Q07-01` static graph validation test (implicit cycle, unbounded retry edge, dangling node, unknown Agent/schema -> all rejected with zero persistence) in `qualityos-workflow/src/test/java/com/qualityos/workflow/WorkflowGraphValidatorTest.java`

---

## Phase 3: User Story 2 - Core Engine, 6 Built-in QA Pipelines & Auto-Heal Rollback (Priority: P1)

**Goal**: Execute `AGENT_NODE`, `DETERMINISTIC_TOOL_NODE` (0 LLM calls), `CONDITION_GATE_NODE` (0 LLM calls), bounded retry loops with 025 `FileRollbackService` rollback on exhaustion, and 6 built-in QA templates (separating zero-clone MCP `PR-CaseGen` from containerized `PR-TestGen`).
**Independent Test**: `TC-Q07-02` and `TC-Q07-03` pass.

- [x] T009 [P] [US2] Create the 6 built-in YAML workflow templates (`PR-CaseGen.yaml` [zero-clone `git.*` MCP diff -> `search_qa_knowledge` -> `case.*` MCP dedupe -> `qa.test_cases.v1` -> `case.*` draft save], `PR-TestGen.yaml`, `UI-Explore-Gen.yaml`, `CI-Failure-Triage.yaml`, `Auto-Heal.yaml`, `Release-Risk-Gate.yaml`, using `ShellTools` `{ executable, arguments }` + `captureFailureAsOutput: true` for shell nodes) and `BuiltinWorkflowCatalog` (with SnakeYAML `LoaderOptions` anti-bomb limits) in `qualityos-workflow/src/main/resources/workflows/builtin/` and `qualityos-workflow/src/main/java/com/qualityos/workflow/BuiltinWorkflowCatalog.java`
- [x] T010 [US2] Implement `DefaultWorkflowEngine` supporting serial DAG traversal, AST-level `TextNode` variable substitution (`{{node.field}}`), `AGENT_NODE` (with Q03 `OutputSchemaSpec`), `DETERMINISTIC_TOOL_NODE` (direct `ToolExecutor.execute("wf:" + workflowRunId, call)` with `ProfileContext` cleared, `captureFailureAsOutput` parsing JSON after first `\n`, 0 LLM calls), `CONDITION_GATE_NODE`, bounded `retryEdges`, 025 `FileRollbackService.rollback(childRunId, List.of(), triggeringPrincipal)` in reverse execution order on retry exhaustion, token/cost aggregation, shared `traceId`, and resume-safe Q05 terminal Webhook enqueue (`workflowRunId + ":r" + resumeCount` or `insertIfAbsent`) in `qualityos-workflow/src/main/java/com/qualityos/workflow/DefaultWorkflowEngine.java`
- [x] T011 [US2] Wire `WorkflowConfiguration` beans in `qualityos-boot/src/main/java/com/qualityos/boot/workflow/WorkflowConfiguration.java`
- [x] T012 [P] [US2] Implement `TC-Q07-02` (`PR-TestGen` E2E with real temp Git Worktree: fail -> heal -> pass -> valid `qa.quality_gate.v1`, deterministic nodes `llm_calls=0`) and `TC-Q07-03` (`Auto-Heal` maxAttempts=2 exhaustion -> exact Worktree SHA-256 rollback via `FileRollbackService` -> `FAILED`) in `qualityos-boot/src/test/java/com/qualityos/boot/workflow/QaWorkflowEndToEndTest.java`

---

## Phase 4: User Story 3 - Parallel Branches, Cancellation Cascade, Resume & Budget Circuit Breaker (Priority: P2)

**Goal**: Context-safe parallel execution, cancellation cascade, zero-repeat `/resume`, and hard token/timeout circuit breaker.
**Independent Test**: `TC-Q07-04`, `TC-Q07-05`, and `TC-Q07-06` pass.

- [x] T013 [US3] Add `PARALLEL_BRANCH_NODE` (`Executors.newVirtualThreadPerTaskExecutor()` with `@SuppressWarnings("PMD.ThreadPoolCreationRule")` + `Semaphore(maxParallelBranches)` + `RuntimeContextSnapshot.capture().wrapCallable(...)`), live `cancel(workflowRunId)` cascading to active child runs and marking downstream nodes `SKIPPED`, `resume(workflowRunId)` skipping `SUCCEEDED` nodes, and `maxTotalTokens`/`maxTimeoutSeconds` circuit breaker (`BUDGET_EXCEEDED`) in `qualityos-workflow/src/main/java/com/qualityos/workflow/DefaultWorkflowEngine.java`
- [x] T014 [P] [US3] Implement `TC-Q07-04` (parallel 3 branches with `ProjectContext`+`traceId` + mid-flight `/cancel`), `TC-Q07-05` (3-node serial fail at node 2 -> `/resume` skips node 1 with exec count=1), and `TC-Q07-06` (token cap 500 circuit breaker `BUDGET_EXCEEDED`) in `qualityos-boot/src/test/java/com/qualityos/boot/workflow/WorkflowResilienceAndBudgetTest.java`

---

## Phase 5: User Story 4 - REST API, CLI `qos-agent workflow run` & Read-Only Vue Page (Priority: P2)

**Goal**: Expose auth/project-scoped workflow REST endpoints, CI CLI subcommand, and read-only Vue console inspector.
**Independent Test**: CLI `CI-Failure-Triage` returns valid JSON; negative cross-project 403 & SSRF 403 pass; Vue builds cleanly with 0 `v-html`.

- [x] T015 [US4] Create `WorkflowApiController` (`POST/GET /api/v1/workflows`, `POST /api/v1/workflows/{name}/runs`, `GET /api/v1/workflow-runs` list, `GET /api/v1/workflow-runs/{id}`, `POST .../cancel`, `POST .../resume`, enforcing `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, `DefaultAccessAuthorizer.matchesProjectScope` -> `403`, `WebhookUrlValidator` -> `403`, `@SuppressFBWarnings("SPRING_ENDPOINT")`) and map `WorkflowValidationException` -> `400` in `qualityos-web/src/main/java/com/qualityos/web/` (include negative 403 security tests)
- [x] T016 [US4] Create `WorkflowCommand` (`qos-agent workflow run <name> --vars <json> --project --env --output json`, Stage-A `enforce-explicit` check, pinned `WorkflowExitCode` `0/1/2/124/130`, pure JSON on stdout, injectable `WorkflowRunner` seam) and register it in `qualityos-cli/src/main/java/com/qualityos/cli/QualityOsCli.java`
- [x] T017 [P] [US4] Add `src/api/workflows.ts`, read-only `src/pages/WorkflowsPage.vue` (zero `v-html`), router entry, `src/components/AdminLayout.vue` nav item (aligned with `AppIcon.vue` `IconName`), EN/ZH i18n labels, and run `npm ci && npm run build` in `qualityos-web/src/main/frontend/`
- [x] T018 [P] [US4] Add REST + CLI `qos-agent workflow run CI-Failure-Triage --output json` test in `qualityos-cli/src/test/java/com/qualityos/cli/command/WorkflowCommandTest.java`

---

## Phase 6: Polish & Harness Sign-off (H1–H5)

- [x] T019 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across all XML reports
- [x] T020 Write `specs/072-deterministic-qa-workflow/acceptance-report.md` and check `[x]` for Q07 in `docs/requirements/qualityos/README.md`

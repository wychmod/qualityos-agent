# Research & Technical Decisions: PRD-Q07 (`072-deterministic-qa-workflow`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V30** (`V30__qa_workflows.sql`), executed **after** Q08 (`073`, **V29**), per `docs/requirements/qualityos/README.md` so DAG order and Flyway order are both strictly monotonic. PostgreSQL DDL uses **`TIMESTAMPTZ`** for all `Instant` columns (`created_at`, `updated_at`, `started_at`, `finished_at`).

## R-02: Safe Condition Expression Language & AST Template Substitution
- **Decision**: Implement a small recursive-descent/token predicate evaluator (`ConditionExpressionEvaluator`) operating exclusively on Jackson `JsonNode` paths (`$.field.subField`) with operators `==`, `!=`, `>`, `>=`, `<`, `<=`, `in`, `&&`, `||`. Substitute `{{...}}` placeholders by walking Jackson `TextNode`s (AST-level) rather than raw JSON string interpolation. Configure YAML `LoaderOptions` anti-bomb limits in `BuiltinWorkflowCatalog` and custom YAML parsing.
- **Rationale**: Prevents RCE/FindSecBugs violations (`SCRIPT_ENGINE_INJECTION` / `SPEL_INJECTION`), JSON injection via untrusted tool stdout, and YAML billion-laughs DoS.

## R-03: Separating Implicit Cycles from Explicit Bounded `RetryLoopEdge` & Two-Mode Validation
- **Decision**: Workflow definitions distinguish regular DAG `edges` from explicit `retryEdges` (each MUST declare `maxAttempts` in `[1, 5]` and a `condition` predicate). `WorkflowGraphValidator` runs in two modes: built-in templates validate structure/retries/schemas at startup (`checkAgentExists=false`, allowing `vars.agentOverrides` and resolving `ProfileRegistry` at run start), while custom `POST /api/v1/workflows` validates with `checkAgentExists=true` (`400` on unknown Agent/Schema).
- **Rationale**: Avoids startup failures when a fresh workspace has not created built-in QA Agent profiles yet, while still failing fast on custom registrations and workflow starts.

## R-04: Resume Semantics, 025 `FileRollbackService` & Concurrency
- **Decision**:
  - `resume(workflowRunId)` loads persisted `workflow_node_executions`, seeds the context with `SUCCEEDED` node outputs, increments `resumeCount`, and resumes from the first un-succeeded node while keeping original `workflowRunId`/`traceId` (Q05 outbox delivery uses `workflowRunId + ":r" + resumeCount` or `insertIfAbsent` to avoid `run_id UNIQUE` conflicts).
  - Exhausted `Auto-Heal` invokes 025's real `FileRollbackService.rollback(childRunId, List.of(), triggeringPrincipal)` in **strict reverse execution order** across all `AGENT_NODE` `childRunId`s in the heal scope.
  - `PARALLEL_BRANCH_NODE` uses standard JDK 21 `Executors.newVirtualThreadPerTaskExecutor()` + `Semaphore(maxParallelBranches)` + `RuntimeContextSnapshot.capture().wrapCallable(...)` (zero JDK preview `StructuredTaskScope`).
- **Rationale**: Guarantees `TC-Q07-03`, `TC-Q07-04`, and `TC-Q07-05` with 100% GA JDK 21 APIs and existing 025 rollback infrastructure.

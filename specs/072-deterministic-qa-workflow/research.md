# Research & Technical Decisions: PRD-Q07 (`072-deterministic-qa-workflow`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V29** (`V29__qa_workflows.sql`) per `docs/requirements/qualityos/README.md`.

## R-02: Safe Condition Expression Language
- **Decision**: Implement a small recursive-descent/token predicate evaluator (`ConditionExpressionEvaluator`) operating exclusively on Jackson `JsonNode` paths (`$.field.subField`) with operators `==`, `!=`, `>`, `>=`, `<`, `<=`, `in`, `&&`, `||`.
- **Rationale**: Using SpEL or JavaScript `ScriptEngine` would open arbitrary remote code execution (RCE) and fail FindSecBugs (`SCRIPT_ENGINE_INJECTION` / `SPEL_INJECTION`). A pure JSON-path comparator is ~150 lines, 100% deterministic, and completely safe.

## R-03: Separating Implicit Cycles from Explicit Bounded `RetryLoopEdge`
- **Decision**: Workflow definitions distinguish regular DAG `edges` from explicit `retryEdges` (each MUST declare `maxAttempts` in `[1, 5]` and a `condition` predicate). `WorkflowGraphValidator` checks regular `edges` form a strict DAG (0 cycles) and every `retryEdge` has `1 <= maxAttempts <= 5` and valid source/target node IDs.
- **Rationale**: Gives `Auto-Heal` bounded self-healing loops while guaranteeing mathematical termination.

## R-04: Resume Semantics
- **Decision**: `resume(workflowRunId)` loads persisted `workflow_node_executions` for that run, seeds the execution context map with outputs of all nodes already in `SUCCEEDED` state, marks `FAILED`/`CANCELLED` nodes ready for re-execution, and resumes graph traversal from the first un-succeeded node while keeping the original `workflowRunId` and `traceId`.
- **Rationale**: Guarantees `TC-Q07-05` — already-succeeded upstream nodes are never re-executed and incur zero duplicate LLM tokens.

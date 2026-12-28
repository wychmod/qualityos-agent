# Research & Technical Decisions: PRD-Q09 (`074-qa-eval-mcp-kit`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V31** (`V31__qa_eval_and_mcp_kit.sql`) per `docs/requirements/qualityos/README.md`.

## R-02: Coexistence with Upstream 059 (`evals/suite-001/`)
- **Decision**: Keep 059's lightweight YAML `EvalSuite` / `EvalSuiteLoader` / `com.qualityos.core.eval.DefaultEvalRunner` / `evals/suite-001/` intact for fast file-only regression runs, while `qualityos-eval` adds `QaEvalEngineImpl` (and `QaEvalConfiguration`, avoiding any class/bean collision), persistent DB-backed golden datasets (`eval_datasets` / `eval_cases`), batch execution over Agents or Q07 Workflows (using existing `qualityos.eval.concurrency`), LLM-as-a-Judge (`eval.judge_score.v1`), and quantitative baseline gating (`GATE_PASSED | GATE_FAILED`). Remove `required = true` from Picocli `EvalCommand.suite` and validate it in `EvalCommand.call()` so `qos-agent eval run ...` parses cleanly.
- **Rationale**: Zero breakage of existing 059 tests and zero bean/class collisions.

## R-03: Deterministic Audit-Sourced Scoring & `RunMode.EVAL` MCP Write Guard
- **Decision**: `DeterministicEvalScorer` queries `RunAuditReader` (`llm_calls` & `tool_invocations` by `runId`) directly rather than trusting model self-reports, checking:
  1. `schemaValid`: `structuredOutput != null` and passes `OutputSchemaSpec`
  2. `requiredToolsHit`: every tool in `case.requiredTools` appears in `tool_invocations` with `record.success() && "REAL".equals(record.executionMode())` (matching actual `ToolInvocationRecord` fields — NOT a non-existent `status == SUCCESS` field)
  3. `forbiddenToolViolations`: count of `tool_invocations` whose `toolName` is in `case.forbiddenTools` (must be `0`)
  4. `withinTokenAndLatencyBudget`: actual `promptTokens + completionTokens <= maxTokens` and `durationMs <= maxLatencyMs`
- `RunMode.EVAL` wires into `EvalRuns.isEval`, `PreflightTestDelivery`, `AgentService.notifyMemoryExtraction`, `LlmMemoryExtractor.gate`, `DefaultLifecycleHookEngine`, `EvalToolGuard` (denying any tool where `!attrs.readOnly() || attrs.sideEffectClass() != SideEffectClass.READ_ONLY` with `[DENIED:EVAL]`), and `McpToolAdapter.executionAttributes()` (`readOnlyHint == true && destructiveHint != true` -> `READ_ONLY_SERIAL`, else `DEFAULT_UNKNOWN`).
- **Rationale**: Re-running the scorer on the same persisted `runId` is 100% deterministic and unannotated/mutating MCP tools cannot escape `RunMode.EVAL`.

## R-04: 14-Domain QA MCP Naming & Annotation Rules
- **Decision**: `McpContractHarness` enforces:
  - Allowed domain prefixes: `case`, `design`, `git`, `ui`, `api`, `data`, `precision`, `perf`, `chaos`, `sec`, `obs`, `metrics`, `env`, `report`
  - Tool name regex: `^(case|design|git|ui|api|data|precision|perf|chaos|sec|obs|metrics|env|report)\.[a-z][a-z0-9_]*$`
  - Non-empty valid JSON Schema (`inputSchema` has `"type": "object"`)
  - Explicit annotations (`readOnlyHint`, `destructiveHint`, `idempotentHint`) present
  - Server config contains zero plaintext secrets (all secret headers/env use `env:` or `config:` references)
  - Optional smoke probe verifies structured error codes and valid `ImageContent` MIME types
- **Rationale**: Catches integration defects across all 14 QA capability domains (including QualityOS Hub `case.*`/`metrics.*`, `qualityos-design` `design.*`, GitHub/CODING `git.*`, `qualityos-precision` `precision.*`, `qualityos-perf` `perf.*`, and `qualityos-env` `env.*`) in seconds via `qos-agent mcp verify`.

# Research & Technical Decisions: PRD-Q09 (`074-qa-eval-mcp-kit`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V31** (`V31__qa_eval_and_mcp_kit.sql`) per `docs/requirements/qualityos/README.md`.

## R-02: Coexistence with Upstream 059 (`evals/suite-001/`)
- **Decision**: Keep 059's lightweight YAML `EvalSuite` / `EvalSuiteLoader` / `evals/suite-001/` intact for fast file-only regression runs, while `qualityos-eval` adds persistent DB-backed golden datasets (`eval_datasets` / `eval_cases`), batch `EvalRunner` over Agents or Q07 Workflows, LLM-as-a-Judge (`eval.judge_score.v1`), and quantitative baseline gating (`GATE_PASSED | GATE_FAILED`).
- **Rationale**: Zero breakage of existing 059 tests and smooth upgrade path.

## R-03: Deterministic Audit-Sourced Scoring
- **Decision**: `DeterministicEvalScorer` queries `RunAuditReader` (`llm_calls` & `tool_invocations` by `runId`) directly rather than trusting model self-reports, checking:
  1. `schemaValid`: `structuredOutput != null` and passes `OutputSchemaSpec`
  2. `requiredToolsHit`: every tool in `case.requiredTools` appears in `tool_invocations` with `status == SUCCESS`
  3. `forbiddenToolViolations`: count of `tool_invocations` whose `toolName` is in `case.forbiddenTools` (must be `0`)
  4. `withinTokenAndLatencyBudget`: actual `promptTokens + completionTokens <= maxTokens` and `durationMs <= maxLatencyMs`
- **Rationale**: Re-running the scorer on the same persisted `runId` is 100% deterministic.

## R-04: 10-Domain QA MCP Naming & Annotation Rules
- **Decision**: `McpContractHarness` enforces:
  - Allowed domain prefixes: `ui`, `api`, `data`, `precision`, `perf`, `chaos`, `sec`, `obs`, `git`, `report`
  - Tool name regex: `^(ui|api|data|precision|perf|chaos|sec|obs|git|report)\.[a-z][a-z0-9_]*$`
  - Non-empty valid JSON Schema (`inputSchema` has `"type": "object"`)
  - Explicit annotations (`readOnlyHint`, `destructiveHint`, `idempotentHint`) present
  - Server config contains zero plaintext secrets (all secret headers/env use `env:` or `config:` references)
  - Optional smoke probe verifies structured error codes and valid `ImageContent` MIME types
- **Rationale**: Catches integration defects across all 10 future QA sub-projects in seconds via `qos-agent mcp verify`.

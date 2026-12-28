# Implementation Plan: Agent Quality Evaluation Engine (`qualityos-eval`) & QA MCP Contract Kit (PRD-Q09)

**Branch**: `074-qa-eval-mcp-kit` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

Add the 13th Maven module **`qualityos-eval`** building on existing 059 `com.qualityos.core.eval.*` and Q03/Q07, plus the 14-domain QA MCP Contract Harness (`McpContractHarness` + `qos-agent mcp verify`):
1. Dual-track Flyway **V31** (`V31__qa_eval_and_mcp_kit.sql`, PostgreSQL `Instant` columns using **`TIMESTAMPTZ`**) for `eval_datasets`, `eval_cases`, `eval_runs`, and `eval_case_results`.
2. `RunMode.EVAL` complete hard side-effect isolation wired across `EvalRuns.isEval`, `PreflightTestDelivery`, `AgentService.notifyMemoryExtraction`, `LlmMemoryExtractor.gate`, `DefaultLifecycleHookEngine`, `EvalToolGuard` (also checking `ToolCatalog`/`ToolExecutionAttributes`), and `McpToolAdapter.executionAttributes()`.
3. `QaEvalEngineImpl` (distinct from 059 `com.qualityos.core.eval.DefaultEvalRunner`) + `DeterministicEvalScorer` (checking `record.success() && "REAL".equals(record.executionMode())`) + `LlmJudgeEvalScorer` (built-in Q03 schema `eval.judge_score.v1`) + `BaselineRegressionGate` + auth/project-scoped REST `/api/v1/eval/*` + CLI `qos-agent eval run --dataset --baseline [--project] [--env]` (removing `required = true` on `EvalCommand.suite` so legacy `eval --suite` stays 100% intact).
4. `McpContractHarness` + CLI `qos-agent mcp verify --server <name> [--project] [--env]` + `docs/requirements/qualityos/MCP-CONTRACT.md` (14 domains incl. `case`, `design`, `git`, `precision`, `perf`, `metrics` & `env`) + Playwright & GitHub read-only MCP benchmark templates (matching exact `McpConfigLoader` keys) & integration fixture.

## Technical Context

- **Language/Version**: JDK 21 (Virtual Threads + `Semaphore` concurrency cap)
- **Primary Dependencies**: Spring Boot 3.5.16, `qualityos-core` (Q03 `QaSchemaCatalog`), `qualityos-workflow` (Q07), `qualityos-tool` (MCP Client SDK 1.1.4), Picocli 4.7.7, Flyway V31 — **ZERO new external Maven dependencies**
- **Storage**: SQLite & PostgreSQL (`V31__qa_eval_and_mcp_kit.sql`, PostgreSQL `Instant` columns MUST use **`TIMESTAMPTZ`**)
- **Testing**: JUnit 5, ArchUnit (`ArchitectureTest`: register `qualityos-eval` in `NON_CORE_MODULES` & `MODULE_PACKAGES`), Fat JAR headless CLI test; `mvn -B clean verify`
- **Constraints**:
  - `qualityos-core` MUST NOT depend on `qualityos-eval` (enforced via `ArchitectureTest` `NON_CORE_MODULES` & `MODULE_PACKAGES`)
  - Bounded `Semaphore` concurrency (`qualityos.eval.concurrency`) + total token cap during Eval batch runs; ZERO `synchronized` around LLM/DB/MCP I/O
  - Rename engine implementation to `QaEvalEngineImpl` & Spring config to `QaEvalConfiguration` (zero class/bean collision with existing 059 `DefaultEvalRunner` & `EvalConfiguration`)
  - All eval samples & judge reasons sanitized via literal `.replaceAll("[\r\n]", "_")` before logging

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–IV. JDK 21 / ReAct / Spring AI / Provider | PASS | Reuses `AgentService` / `WorkflowEngine` and `QaSchemaCatalog` |
| V–VII. Tool / Audit / Sandbox | PASS | Deterministic scoring reads directly from `llm_calls` & `tool_invocations`; `McpContractHarness` lives in `qualityos-tool/mcp` |
| VIII. Dependency inversion | PASS | `qualityos-eval` depends on `qualityos-core` ports; zero reverse dependency |
| IX. Demonstrable stories | PASS | `TC-Q09-01`..`06` + 059 regressions complete QualityOS v1.0.0 gate |

## Project Structure

```text
pom.xml                                                                  # MODIFY: add <module>qualityos-eval</module> AND <dependencyManagement> entry
qualityos-core/src/main/
├── resources/schemas/qa/eval.judge_score.v1.schema.json                 # NEW Q03 built-in judge schema
└── java/com/qualityos/core/
    ├── run/RunMode.java                                                 # MODIFY: add EVAL mode
    ├── hook/DefaultLifecycleHookEngine.java                             # MODIFY: treat RunMode.EVAL identically to PREFLIGHT
    ├── agent/AgentService.java                                          # MODIFY: suppress notifyMemoryExtraction for RunMode.EVAL
    ├── schema/QaSchemaCatalog.java                                      # MODIFY: register eval.judge_score.v1
    └── eval/
        ├── EvalRuns.java                                                # MODIFY: isEval(RunContext) returns true for RunMode.EVAL
        ├── EvalToolGuard.java                                           # MODIFY: also check ToolCatalog/ToolExecutionAttributes (!readOnly || sideEffectClass != READ_ONLY -> [DENIED:EVAL])
        ├── EvalTaskType.java                                            # NEW TEST_CASE_GEN, FAILURE_TRIAGE, AUTO_HEAL, RISK_GATE
        ├── EvalGateStatus.java                                          # NEW GATE_PASSED, GATE_FAILED
        ├── EvalDataset.java / EvalCase.java / EvalRun.java / EvalCaseResult.java # NEW
        ├── EvalScorer.java / EvalCaseScore.java                         # NEW SPI
        ├── EvalDatasetStore.java / EvalRunStore.java                    # NEW SPIs
        └── EvalEngine.java                                              # NEW port (importDataset, runEval, getRun)

qualityos-memory/src/main/java/com/qualityos/memory/
└── LlmMemoryExtractor.java                                              # MODIFY: gate() skips RunMode.EVAL

qualityos-eval/                                                          # NEW MAVEN MODULE
├── pom.xml                                                              # depends on qualityos-core + qualityos-workflow + slf4j-api + spotbugs-annotations (provided)
└── src/main/java/com/qualityos/eval/
    ├── DeterministicEvalScorer.java                                     # NEW zero-cost audit-backed scorer (record.success() && "REAL".equals(record.executionMode()))
    ├── LlmJudgeEvalScorer.java                                          # NEW Q03 eval.judge_score.v1 rubric scorer (marks JUDGE_ERROR on failure)
    ├── BaselineRegressionGate.java                                      # NEW passRateDrop > 3% | forbiddenTools > 0 | avgTokenIncrease > 30%
    ├── QaEvalEngineImpl.java                                            # NEW bounded Semaphore virtual-thread runner enforcing RunMode.EVAL (NO collision with 059 DefaultEvalRunner)
    └── package-info.java

qualityos-tool/src/main/java/com/qualityos/tool/mcp/
├── McpToolAdapter.java                                                  # MODIFY: implement executionAttributes() (readOnlyHint==true && destructiveHint!=true -> READ_ONLY_SERIAL, else DEFAULT_UNKNOWN)
├── McpContractRule.java / McpContractViolation.java / McpContractReport.java # NEW
└── McpContractHarness.java                                              # NEW validates naming, schema, hints, error codes, creds, ImageContent

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V31__qa_eval_and_mcp_kit.sql                              # NEW
│   └── postgresql/V31__qa_eval_and_mcp_kit.sql                          # NEW (TIMESTAMPTZ for all Instant cols!)
└── java/com/qualityos/storage/eval/
    ├── EvalDatasetEntity.java / EvalCaseEntity.java / EvalRunEntity.java / EvalCaseResultEntity.java
    ├── EvalDatasetRepository.java / EvalCaseRepository.java / EvalRunRepository.java / EvalCaseResultRepository.java
    └── JpaEvalStore.java

qualityos-web/src/main/java/com/qualityos/web/api/
└── EvalApiController.java                                               # NEW POST/GET /api/v1/eval/datasets, POST /api/v1/eval/runs, GET /api/v1/eval/runs/{id} (AccessAuthorizer, ProjectScopeRequestSupport, matchesProjectScope 403, @SuppressFBWarnings("SPRING_ENDPOINT"))

qualityos-cli/src/main/java/com/qualityos/cli/
├── command/EvalCommand.java                                             # MODIFY: remove required=true on --suite (validate in call() -> INPUT_ERROR); add `run --dataset --baseline [--project] [--env] --output json` (EvalExitCode.GATE_FAILED = 4)
├── command/McpCommand.java                                              # NEW `qos-agent mcp verify --server <name> [--project] [--env] --output json` (McpVerifyExitCode 0/1/2/3)
└── QualityOsCli.java                                                    # MODIFY: register McpCommand (exact path: com/qualityos/cli/QualityOsCli.java)

qualityos-boot/
├── pom.xml                                                              # MODIFY: depend on qualityos-eval
├── src/main/java/com/qualityos/boot/eval/QaEvalConfiguration.java       # NEW distinct Spring wiring (does NOT collide with 059 EvalConfiguration)
└── src/test/java/com/qualityos/arch/ArchitectureTest.java               # MODIFY: register qualityos-eval in NON_CORE_MODULES & MODULE_PACKAGES

docs/requirements/qualityos/MCP-CONTRACT.md                              # NEW 14-domain QA MCP specification (case, design, git, ui, api, data, precision, perf, chaos, sec, obs, metrics, env, report)
examples/mcp-templates/playwright-mcp.yaml                               # NEW benchmark config template using exact McpConfigLoader keys (servers:, project_id, target_env)
examples/mcp-templates/github-readonly-mcp.yaml                          # NEW benchmark read-only GitHub MCP template (X-MCP-Readonly: true, repos/pull_requests/actions) + CODING adapter notes
```

## Ordinary-Model Execution Guardrails

1. **Preserve 059 `qos-agent eval --suite ...`**: Remove `required = true` from `EvalCommand.suite` (Picocli otherwise rejects `qos-agent eval run ...` before reaching the subcommand!), validate `suite != null` programmatically in `EvalCommand.call()` returning `EvalExitCode.INPUT_ERROR.code()`, and add `run` as a subcommand so ZERO existing 059 CLI tests break.
2. **Avoid Class & Bean Collisions**: Name the new engine `com.qualityos.eval.QaEvalEngineImpl` (NEVER `DefaultEvalRunner`, which already exists in `com.qualityos.core.eval`) and wire it in `QaEvalConfiguration` (distinct from existing `EvalConfiguration`).
3. **Complete `RunMode.EVAL` Isolation**: Wire `RunMode.EVAL` across `EvalRuns.isEval`, `PreflightTestDelivery` (0 real HTTP notifies), `AgentService.notifyMemoryExtraction`, `LlmMemoryExtractor.gate`, `DefaultLifecycleHookEngine` (same as `PREFLIGHT`), `EvalToolGuard` (blocking `!readOnly || sideEffectClass != READ_ONLY` with `[DENIED:EVAL]`), and `McpToolAdapter.executionAttributes()`.
4. **Never fake passing judge scores**: If `LlmJudgeEvalScorer` receives invalid JSON after Q03 repair attempts, set `judgeStatus = "JUDGE_ERROR"` and fail the case (`passed = false`).
5. **Verification**: `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations (`qualityos-eval` follows Principle VIII modular extension).

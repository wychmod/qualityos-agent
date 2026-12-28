# Implementation Plan: Agent Quality Evaluation Engine (`qualityos-eval`) & QA MCP Contract Kit (PRD-Q09)

**Branch**: `074-qa-eval-mcp-kit` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

Add the 13th Maven module **`qualityos-eval`** building on existing 059 `com.qualityos.core.eval.*` and Q03/Q07, plus the 10-domain QA MCP Contract Harness (`McpContractHarness` + `qos-agent mcp verify`):
1. Dual-track Flyway **V31** (`V31__qa_eval_and_mcp_kit.sql`) for `eval_datasets`, `eval_cases`, `eval_runs`, and `eval_case_results`.
2. `RunMode.EVAL` hard side-effect isolation (0 outbound real notifications, 0 implicit memory extraction, isolated/blocked writes).
3. `EvalRunner` + `DeterministicEvalScorer` (audit-table truth) + `LlmJudgeEvalScorer` (built-in Q03 schema `eval.judge_score.v1`) + `BaselineRegressionGate` + REST `/api/v1/eval/*` + CLI `qos-agent eval run --dataset --baseline` (preserving existing `eval --suite`).
4. `McpContractHarness` + CLI `qos-agent mcp verify --server <name>` + `docs/requirements/qualityos/MCP-CONTRACT.md` + Playwright MCP benchmark template & integration fixture.

## Technical Context

- **Language/Version**: JDK 21 (Virtual Threads + `Semaphore` concurrency cap)
- **Primary Dependencies**: Spring Boot 3.5.16, `qualityos-core` (Q03 `QaSchemaCatalog`), `qualityos-workflow` (Q07), `qualityos-tool` (MCP Client SDK 1.1.4), Picocli 4.7.7, Flyway V31 — **ZERO new external Maven dependencies**
- **Storage**: SQLite & PostgreSQL (`V31__qa_eval_and_mcp_kit.sql`)
- **Testing**: JUnit 5, ArchUnit (`ArchitectureTest`), Fat JAR headless CLI test; `mvn -B clean verify`
- **Constraints**:
  - `qualityos-core` MUST NOT depend on `qualityos-eval` (verify in `ArchitectureTest`)
  - Bounded `Semaphore` concurrency + total token cap during Eval batch runs; ZERO `synchronized` around LLM/DB/MCP I/O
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
pom.xml                                                                  # MODIFY: add <module>qualityos-eval</module>
qualityos-core/src/main/
├── resources/schemas/qa/eval.judge_score.v1.schema.json                 # NEW Q03 built-in judge schema
└── java/com/qualityos/core/
    ├── run/RunMode.java                                                 # MODIFY: add EVAL mode
    ├── schema/QaSchemaCatalog.java                                      # MODIFY: register eval.judge_score.v1
    └── eval/
        ├── EvalTaskType.java                                            # NEW TEST_CASE_GEN, FAILURE_TRIAGE, AUTO_HEAL, RISK_GATE
        ├── EvalGateStatus.java                                          # NEW GATE_PASSED, GATE_FAILED
        ├── EvalDataset.java / EvalCase.java / EvalRun.java / EvalCaseResult.java # NEW
        ├── EvalScorer.java / EvalCaseScore.java                         # NEW SPI
        ├── EvalDatasetStore.java / EvalRunStore.java                    # NEW SPIs
        └── EvalEngine.java                                              # NEW port (importDataset, runEval, getRun)

qualityos-eval/                                                          # NEW MAVEN MODULE
├── pom.xml                                                              # depends on qualityos-core + qualityos-workflow
└── src/main/java/com/qualityos/eval/
    ├── DeterministicEvalScorer.java                                     # NEW zero-cost audit-backed scorer
    ├── LlmJudgeEvalScorer.java                                          # NEW Q03 eval.judge_score.v1 rubric scorer (marks JUDGE_ERROR on failure)
    ├── BaselineRegressionGate.java                                      # NEW passRateDrop > 3% | forbiddenTools > 0 | avgTokenIncrease > 30%
    ├── DefaultEvalRunner.java                                           # NEW bounded Semaphore virtual-thread runner enforcing RunMode.EVAL
    └── package-info.java

qualityos-tool/src/main/java/com/qualityos/tool/mcp/
├── McpContractRule.java / McpContractViolation.java / McpContractReport.java # NEW
└── McpContractHarness.java                                              # NEW validates naming, schema, hints, error codes, creds, ImageContent

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V31__qa_eval_and_mcp_kit.sql                              # NEW
│   └── postgresql/V31__qa_eval_and_mcp_kit.sql                          # NEW
└── java/com/qualityos/storage/eval/
    ├── EvalDatasetEntity.java / EvalCaseEntity.java / EvalRunEntity.java / EvalCaseResultEntity.java
    ├── EvalDatasetRepository.java / EvalCaseRepository.java / EvalRunRepository.java / EvalCaseResultRepository.java
    └── JpaEvalStore.java

qualityos-web/src/main/java/com/qualityos/web/api/
└── EvalApiController.java                                               # NEW POST/GET /api/v1/eval/datasets, POST /api/v1/eval/runs, GET /api/v1/eval/runs/{id}

qualityos-cli/src/main/java/com/qualityos/cli/command/
├── EvalCommand.java                                                     # MODIFY: keep --suite compat + add `run --dataset --baseline --output json` subcommand
├── McpCommand.java                                                      # NEW `qos-agent mcp verify --server <name> --output json`
└── QualityOsCli.java                                                    # MODIFY: register McpCommand

qualityos-boot/
├── pom.xml                                                              # MODIFY: depend on qualityos-eval
├── src/main/java/com/qualityos/boot/eval/EvalConfiguration.java         # NEW Spring wiring
└── src/test/java/com/qualityos/arch/ArchitectureTest.java               # MODIFY: enforce core !-> eval

docs/requirements/qualityos/MCP-CONTRACT.md                              # NEW 10-domain QA MCP specification
examples/mcp-templates/playwright-mcp.yaml                               # NEW benchmark config template
```

## Ordinary-Model Execution Guardrails

1. **Preserve 059 `qos-agent eval --suite ...`**: Add `run` as a Picocli subcommand on `EvalCommand` while keeping `EvalCommand.call()` handling `--suite` when no subcommand is given so ZERO existing 059 CLI tests break.
2. **Enforce `RunMode.EVAL` in 3 places**: (a) `NotifyTools` / `ControlledTestDelivery` returns simulated dry-run success with `0` real HTTP webhook calls; (b) `ToolExecutor` denies unpermitted write tools in Eval mode; (c) memory candidate extractor skips all `RunMode.EVAL` runs.
3. **Never fake passing judge scores**: If `LlmJudgeEvalScorer` receives invalid JSON after Q03 repair attempts, set `judgeStatus = "JUDGE_ERROR"` and fail the case (`passed = false`).
4. **Verification**: `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations (`qualityos-eval` follows Principle VIII modular extension).

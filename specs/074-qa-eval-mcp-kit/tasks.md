# Tasks: Agent Quality Evaluation Engine (`qualityos-eval`) & QA MCP Contract Kit (PRD-Q09)

**Input**: Design documents from `specs/074-qa-eval-mcp-kit/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/eval-and-mcp-contract.md`

## Mandatory Execution Guardrails
- `qualityos-core` MUST NOT depend on `qualityos-eval` (add ArchUnit rule in `ArchitectureTest`).
- Keep existing 059 `qos-agent eval --suite ...` 100% backward-compatible.
- Enforce `RunMode.EVAL` zero real external notifications, zero memory candidates, and bounded `Semaphore` concurrency (zero `synchronized` around LLM/DB/MCP I/O).
- Sanitize eval prompts & judge reasons with literal `.replaceAll("[\r\n]", "_")` before logging.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Module Scaffolding, Core Extensions & V31 Schema

- [ ] T001 [P] Add `RunMode.EVAL` in `qualityos-core/src/main/java/com/qualityos/core/run/RunMode.java` and register `eval.judge_score.v1` JSON Schema in `qualityos-core/src/main/resources/schemas/qa/eval.judge_score.v1.schema.json` & `QaSchemaCatalog.java`
- [ ] T002 [P] Create `EvalTaskType`, `EvalGateStatus`, `EvalDataset`, `EvalCase`, `EvalRun`, `EvalCaseResult`, `EvalScorer`, `EvalCaseScore`, `EvalDatasetStore`, `EvalRunStore`, and `EvalEngine` ports in `qualityos-core/src/main/java/com/qualityos/core/eval/`
- [ ] T003 Scaffold Maven module `qualityos-eval/pom.xml` + `package-info.java`, register `<module>qualityos-eval</module>` in parent `pom.xml`, and add dependency in `qualityos-boot/pom.xml`
- [ ] T004 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V31__qa_eval_and_mcp_kit.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V31__qa_eval_and_mcp_kit.sql`
- [ ] T005 Implement JPA entities, repositories, and `JpaEvalStore` in `qualityos-storage/src/main/java/com/qualityos/storage/eval/`
- [ ] T006 [P] Add ArchUnit rule (`core !-> eval`) in `qualityos-boot/src/test/java/com/qualityos/arch/ArchitectureTest.java` and V31 migration test in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV31EvalFrameworkTest.java`

---

## Phase 2: User Story 1 - `RunMode.EVAL` Isolation & Deterministic Audit Scoring (Priority: P1) 🎯 MVP

**Goal**: Golden datasets run safely under `RunMode.EVAL` (zero external notifies/memory writes) and deterministic scores reconcile identically with `llm_calls` & `tool_invocations`.
**Independent Test**: `TC-Q09-01` and `TC-Q09-04` pass.

- [ ] T007 [US1] Enforce `RunMode.EVAL` hard isolation: simulate/block real outbound `notify` in `NotifyTools`, block unauthorized write tools in `ToolExecutor`, and suppress memory candidate extraction in `qualityos-tool` & `qualityos-core`
- [ ] T008 [US1] Implement `DeterministicEvalScorer` querying `RunAuditReader` (`llm_calls` & `tool_invocations`) for JSON Schema compliance, required tool hits, forbidden tool violations, and token/latency budgets in `qualityos-eval/src/main/java/com/qualityos/eval/DeterministicEvalScorer.java`
- [ ] T009 [US1] Implement `DefaultEvalRunner` with bounded concurrency `Semaphore`, total budget guard, `RuntimeContextSnapshot` propagation, and Agent/Workflow replay under `RunMode.EVAL` in `qualityos-eval/src/main/java/com/qualityos/eval/DefaultEvalRunner.java`
- [ ] T010 [P] [US1] Implement `TC-Q09-01` (5-case dataset audit reconciliation & repeat-score determinism) and `TC-Q09-04` (`RunMode.EVAL` blocks real `notify`, writes, and memory candidates) in `qualityos-boot/src/test/java/com/qualityos/boot/eval/EvalRunnerAndIsolationTest.java`

---

## Phase 3: User Story 2 - Baseline Regression Gate, LLM-as-a-Judge & CI CLI (Priority: P1)

**Goal**: Quantitative baseline comparison (`GATE_PASSED`/`GATE_FAILED`), Q03-validated `LlmJudgeEvalScorer`, REST `/api/v1/eval/*`, and `qos-agent eval run --dataset --baseline`.
**Independent Test**: `TC-Q09-02` and `TC-Q09-03` pass.

- [ ] T011 [P] [US2] Implement `LlmJudgeEvalScorer` invoking judge model with `eval.judge_score.v1` Q03 schema (persisting weighted criteria & deductions; marking `JUDGE_ERROR` and `passed=false` on unrepairable invalid output) in `qualityos-eval/src/main/java/com/qualityos/eval/LlmJudgeEvalScorer.java`
- [ ] T012 [P] [US2] Implement `BaselineRegressionGate` evaluating `passRateDrop > 0.03`, `forbiddenToolCount > 0`, and `avgTokenIncrease > 0.30` -> `GATE_FAILED` in `qualityos-eval/src/main/java/com/qualityos/eval/BaselineRegressionGate.java`
- [ ] T013 [US2] Wire `EvalConfiguration` in `qualityos-boot`, create `EvalApiController` in `qualityos-web`, and add `run --dataset --baseline --output json` subcommand to `EvalCommand` (preserving legacy `--suite`) in `qualityos-cli/src/main/java/com/qualityos/cli/command/EvalCommand.java`
- [ ] T014 [P] [US2] Implement `TC-Q09-02` (baseline `GATE_PASSED` vs degraded `GATE_FAILED` + non-zero CLI exit) and `TC-Q09-03` (`eval.judge_score.v1` weighted score + malformed judge -> `JUDGE_ERROR`) in `qualityos-boot/src/test/java/com/qualityos/boot/eval/EvalGateAndJudgeTest.java`

---

## Phase 4: User Story 3 - 10-Domain QA MCP Contract Harness & Playwright Benchmark (Priority: P2)

**Goal**: Publish 10-domain MCP contract spec, deliver `McpContractHarness` + `qos-agent mcp verify --server <name>`, and verify Playwright MCP -> Q04 -> Q07 -> Q03 integration.
**Independent Test**: `TC-Q09-05` and `TC-Q09-06` pass.

- [ ] T015 [P] [US3] Write the authoritative 10-domain QA MCP Contract specification in `docs/requirements/qualityos/MCP-CONTRACT.md` and benchmark config template in `examples/mcp-templates/playwright-mcp.yaml`
- [ ] T016 [US3] Implement `McpContractHarness`, `McpContractRule`, `McpContractViolation`, and `McpContractReport` validating `<domain>.<verb>_<noun>` naming, JSON Schema validity, `readOnlyHint`/`destructiveHint`/`idempotentHint`, error code compliance, `env:`/`config:` credential refs, and `ImageContent` MIME rules in `qualityos-tool/src/main/java/com/qualityos/tool/mcp/`
- [ ] T017 [US3] Create `McpCommand` (`qos-agent mcp verify --server <name> --output json`) and register it in `QualityOsCli` in `qualityos-cli/src/main/java/com/qualityos/cli/`
- [ ] T018 [P] [US3] Implement `TC-Q09-05` (`mcp verify` against compliant local test MCP -> exit 0 vs broken MCP -> exact violations & non-zero exit) in `qualityos-tool/src/test/java/com/qualityos/tool/mcp/McpContractHarnessTest.java`
- [ ] T019 [P] [US3] Implement `TC-Q09-06` benchmark Playwright-protocol MCP fixture -> tool discovery -> Q04 screenshot attachment -> Q07 `UI-Explore-Gen` -> Q03 structured output E2E test in `qualityos-boot/src/test/java/com/qualityos/boot/eval/PlaywrightMcpBenchmarkTest.java`

---

## Phase 5: Polish & Final v1.0.0 Harness Sign-off (H1–H5)

- [ ] T020 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across `TC-Q09-01`..`06`, 059 regressions, and all prior Q01–Q08 suites
- [ ] T021 Write `specs/074-qa-eval-mcp-kit/acceptance-report.md` and check `[x]` for Q09 in `docs/requirements/qualityos/README.md`

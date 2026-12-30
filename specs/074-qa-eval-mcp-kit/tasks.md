# Tasks: Agent Quality Evaluation Engine (`qualityos-eval`) & QA MCP Contract Kit (PRD-Q09)

**Input**: Design documents from `specs/074-qa-eval-mcp-kit/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/eval-and-mcp-contract.md`

## Mandatory Execution Guardrails
- `qualityos-core` MUST NOT depend on `qualityos-eval` (register in root `pom.xml` `<modules>` + `<dependencyManagement>` AND `ArchitectureTest` `NON_CORE_MODULES` + `MODULE_PACKAGES`).
- PostgreSQL V31 `Instant` columns (`created_at`, `started_at`, `finished_at`) MUST use **`TIMESTAMPTZ`** (NEVER `BIGINT`).
- Rename engine class to `QaEvalEngineImpl` and config to `QaEvalConfiguration` (zero collision with existing 059 `com.qualityos.core.eval.DefaultEvalRunner` & `EvalConfiguration`).
- Remove `required = true` from Picocli `EvalCommand.suite` and validate programmatically in `EvalCommand.call()` so `qos-agent eval run ...` parses cleanly while keeping 059 `qos-agent eval --suite ...` 100% backward-compatible.
- Enforce `RunMode.EVAL` across `EvalRuns.isEval`, `PreflightTestDelivery`, `AgentService`, `LlmMemoryExtractor`, `DefaultLifecycleHookEngine`, `EvalToolGuard` (checking `ToolExecutionAttributes`), and `McpToolAdapter.executionAttributes()`, with bounded `qualityos.eval.concurrency` `Semaphore` (zero `synchronized` around LLM/DB/MCP I/O).
- Sanitize eval prompts & judge reasons with literal `.replaceAll("[\r\n]", "_")` before logging.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Module Scaffolding, Core Extensions & V31 Schema

- [x] T001 [P] Add `RunMode.EVAL` in `qualityos-core/src/main/java/com/qualityos/core/run/RunMode.java` and register `eval.judge_score.v1` JSON Schema in `qualityos-core/src/main/resources/schemas/qa/eval.judge_score.v1.schema.json` & `QaSchemaCatalog.java`
- [x] T002 [P] Create `EvalTaskType`, `EvalGateStatus`, `EvalDataset`, `EvalCase`, `EvalRun`, `EvalCaseResult`, `EvalScorer`, `EvalCaseScore`, `EvalDatasetStore`, `EvalRunStore`, and `EvalEngine` ports in `qualityos-core/src/main/java/com/qualityos/core/eval/`
- [x] T003 Scaffold Maven module `qualityos-eval/pom.xml` (`qualityos-core`, `qualityos-workflow`, `slf4j-api`, `spotbugs-annotations` provided) + `package-info.java`, register `<module>qualityos-eval</module>` AND `<dependencyManagement>` entry in root `pom.xml`, and add dependency in `qualityos-boot/pom.xml`
- [x] T004 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V31__qa_eval_and_mcp_kit.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V31__qa_eval_and_mcp_kit.sql` (PG uses **`TIMESTAMPTZ`** for `created_at`/`started_at`/`finished_at`)
- [x] T005 Implement JPA entities, repositories, and `JpaEvalStore` in `qualityos-storage/src/main/java/com/qualityos/storage/eval/`
- [x] T006 [P] Register `qualityos-eval` in `NON_CORE_MODULES` & `MODULE_PACKAGES` in `qualityos-boot/src/test/java/com/qualityos/arch/ArchitectureTest.java` (asserting `core !-> eval`) and add V31 migration test in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV31EvalFrameworkTest.java`

---

## Phase 2: User Story 1 - `RunMode.EVAL` Isolation & Deterministic Audit Scoring (Priority: P1) 🎯 MVP

**Goal**: Golden datasets run safely under `RunMode.EVAL` (zero external notifies/memory writes, mutating built-in & MCP tools blocked) and deterministic scores reconcile identically with `llm_calls` & `tool_invocations`.
**Independent Test**: `TC-Q09-01` and `TC-Q09-04` pass.

- [x] T007 [US1] Wire `RunMode.EVAL` end-to-end: update `EvalRuns.isEval(RunContext)`, `AgentService.notifyMemoryExtraction`, `LlmMemoryExtractor.gate`, `DefaultLifecycleHookEngine` (same handling as `PREFLIGHT`), `PreflightTestDelivery` for `notify`, extend `EvalToolGuard` to check `ToolCatalog`/`ToolExecutionAttributes` (`!readOnly || sideEffectClass != READ_ONLY` -> `[DENIED:EVAL]`), and implement `McpToolAdapter.executionAttributes()` (`readOnlyHint==true && destructiveHint!=true` -> `READ_ONLY_SERIAL`, else `DEFAULT_UNKNOWN`) in `qualityos-core`, `qualityos-memory`, and `qualityos-tool`
- [x] T008 [US1] Implement `DeterministicEvalScorer` querying `RunAuditReader` (`llm_calls` & `tool_invocations`) checking JSON Schema compliance, required tool hits (`record.success() && "REAL".equals(record.executionMode())`), forbidden tool violations, and token/latency budgets in `qualityos-eval/src/main/java/com/qualityos/eval/DeterministicEvalScorer.java`
- [x] T009 [US1] Implement `QaEvalEngineImpl` (distinct from 059 `DefaultEvalRunner`) with bounded concurrency `Semaphore` (`qualityos.eval.concurrency`), total budget guard, `RuntimeContextSnapshot` propagation, and Agent/Workflow replay under `RunMode.EVAL` in `qualityos-eval/src/main/java/com/qualityos/eval/QaEvalEngineImpl.java`
- [x] T010 [P] [US1] Implement `TC-Q09-01` (5-case dataset audit reconciliation & repeat-score determinism) and `TC-Q09-04` (`RunMode.EVAL` blocks real `notify`, mutating built-in & unannotated MCP writes with `[DENIED:EVAL]`, and memory candidates) in `qualityos-boot/src/test/java/com/qualityos/boot/eval/EvalRunnerAndIsolationTest.java`

---

## Phase 3: User Story 2 - Baseline Regression Gate, LLM-as-a-Judge & CI CLI (Priority: P1)

**Goal**: Quantitative baseline comparison (`GATE_PASSED`/`GATE_FAILED`), Q03-validated `LlmJudgeEvalScorer`, auth/project-scoped REST `/api/v1/eval/*`, and `qos-agent eval run --dataset --baseline`.
**Independent Test**: `TC-Q09-02` and `TC-Q09-03` pass.

- [x] T011 [P] [US2] Implement `LlmJudgeEvalScorer` invoking judge model with `eval.judge_score.v1` Q03 schema (persisting weighted criteria & deductions; marking `JUDGE_ERROR` and `passed=false` on unrepairable invalid output) in `qualityos-eval/src/main/java/com/qualityos/eval/LlmJudgeEvalScorer.java`
- [x] T012 [P] [US2] Implement `BaselineRegressionGate` evaluating `passRateDrop > 0.03`, `forbiddenToolCount > 0`, and `avgTokenIncrease > 0.30` -> `GATE_FAILED` in `qualityos-eval/src/main/java/com/qualityos/eval/BaselineRegressionGate.java`
- [x] T013 [US2] Create distinct `QaEvalConfiguration` in `qualityos-boot/src/main/java/com/qualityos/boot/eval/QaEvalConfiguration.java`, create `EvalApiController` (enforcing `AccessAuthorizer`, `ProjectScopeRequestSupport`, cross-project `403` on `datasetId`/`baselineEvalRunId`/`evalRunId`, `@SuppressFBWarnings("SPRING_ENDPOINT")`) in `qualityos-web`, and update `EvalCommand` (remove `required = true` on `--suite`, validate in `call()`, add `run --dataset --baseline [--project] [--env] --output json` with `EvalExitCode.GATE_FAILED = 4`) in `qualityos-cli/src/main/java/com/qualityos/cli/command/EvalCommand.java`
- [x] T014 [P] [US2] Implement `TC-Q09-02` (baseline `GATE_PASSED` vs degraded `GATE_FAILED` + exit `4`, plus negative cross-project 403 REST test) and `TC-Q09-03` (`eval.judge_score.v1` weighted score + malformed judge -> `JUDGE_ERROR`) in `qualityos-boot/src/test/java/com/qualityos/boot/eval/EvalGateAndJudgeTest.java`

---

## Phase 4: User Story 3 - 14-Domain QA MCP Contract Harness & Benchmark Templates (Priority: P2)

**Goal**: Publish 14-domain MCP contract spec (incl. `case`, `design`, `git`, `precision`, `perf`, `metrics` & `env`), deliver `McpContractHarness` + `qos-agent mcp verify --server <name>`, and verify Playwright MCP -> Q04 -> Q07 -> Q03 integration plus GitHub read-only / CODING thin-adapter templates.
**Independent Test**: `TC-Q09-05` and `TC-Q09-06` pass.

- [x] T015 [P] [US3] Write the authoritative 14-domain QA MCP Contract specification (incl. `case.*`/`metrics.*` QualityOS Hub tools, `design.*`, `git.*` GitHub/CODING adapter, `precision.*`, `perf.*`, `env.*`) in `docs/requirements/qualityos/MCP-CONTRACT.md`, and benchmark config templates using exact `McpConfigLoader` keys (`servers:`, `project_id`, `target_env`) in `examples/mcp-templates/playwright-mcp.yaml` and `examples/mcp-templates/github-readonly-mcp.yaml`
- [x] T016 [US3] Implement `McpContractHarness`, `McpContractRule`, `McpContractViolation`, and `McpContractReport` validating `<domain>.<verb>_<noun>` naming, JSON Schema validity, `readOnlyHint`/`destructiveHint`/`idempotentHint`, error code compliance, `env:`/`config:` credential refs, and `ImageContent` MIME rules in `qualityos-tool/src/main/java/com/qualityos/tool/mcp/`
- [x] T017 [US3] Create `McpCommand` (`qos-agent mcp verify --server <name> [--project] [--env] --output json`, pinned `McpVerifyExitCode` `0/1/2/3`) and register it in `qualityos-cli/src/main/java/com/qualityos/cli/QualityOsCli.java`
- [x] T018 [P] [US3] Implement `TC-Q09-05` (`mcp verify` against compliant local test MCP -> exit 0 vs broken MCP -> exact violations & non-zero exit) in `qualityos-tool/src/test/java/com/qualityos/tool/mcp/McpContractHarnessTest.java`
- [x] T019 [P] [US3] Implement `TC-Q09-06` benchmark Playwright-protocol MCP fixture -> tool discovery -> Q04 screenshot attachment -> Q07 `UI-Explore-Gen` -> Q03 structured output E2E test in `qualityos-boot/src/test/java/com/qualityos/boot/eval/PlaywrightMcpBenchmarkTest.java`

---

## Phase 5: Polish & Final v1.0.0 Harness Sign-off (H1–H5)

- [x] T020 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across `TC-Q09-01`..`06`, 059 regressions, and all prior Q01–Q08 suites
- [x] T021 Write `specs/074-qa-eval-mcp-kit/acceptance-report.md` and check `[x]` for Q09 in `docs/requirements/qualityos/README.md`

# Tasks: Structured Output & JSON Schema Hard Contract (PRD-Q03)

**Input**: Design documents from `specs/068-structured-output-contract/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/structured-output-api.md`

## Mandatory Execution Guardrails
- Check actual `com.networknt:json-schema-validator:3.0.0` API classes via `javap` before coding `StructuredOutputValidator`.
- Keep all existing constructors on `ProviderRequest`, `ModelCapability`, `Profile`, `SingleRunRequest`, `SingleRunOutput` via delegating overloads.
- Sanitize untrusted model text / schema error paths with literal `.replaceAll("[\r\n]", "_")` before logging.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Setup & Core Schema Engine (Blocking Prerequisites)

- [ ] T001 Add `com.networknt:json-schema-validator` dependency (version inherited from parent POM `3.0.0`) in `qualityos-core/pom.xml`
- [ ] T002 [P] Create `InvalidSchemaException` in `qualityos-core/src/main/java/com/qualityos/core/schema/InvalidSchemaException.java`
- [ ] T003 [P] Create `StructuredOutputValidationResult(boolean valid, JsonNode parsedJson, List<String> errors, boolean strippedFence)` in `qualityos-core/src/main/java/com/qualityos/core/schema/StructuredOutputValidationResult.java`
- [ ] T004 Create `StructuredOutputValidator` wrapping `json-schema-validator:3.0.0` (schema syntax compilation check, optional outer ```` ```json ```` fence stripping when `strict == false`, exact JSON-pointer error list) in `qualityos-core/src/main/java/com/qualityos/core/schema/StructuredOutputValidator.java`
- [ ] T005 Create `OutputSchemaSpec(String name, String schemaVersion, String jsonSchema, boolean strict, int maxRepairAttempts)` validating name regex `^[a-zA-Z0-9._-]{1,128}$`, `maxRepairAttempts` in `[0, 3]` (default 2), and compiling schema eagerly in `qualityos-core/src/main/java/com/qualityos/core/schema/OutputSchemaSpec.java`

---

## Phase 2: User Story 1 - Built-in QA Schema Catalog & Upfront Validation (Priority: P1) 🎯 MVP

**Goal**: 4 versioned QA JSON Schemas registered and validated; invalid schemas rejected with 0 LLM calls.
**Independent Test**: `TC-Q03-04` and `TC-Q03-05` pass.

- [ ] T006 [P] [US1] Create built-in JSON Schemas (`qa.test_plan.v1.schema.json`, `qa.test_cases.v1.schema.json`, `qa.failure_triage.v1.schema.json`, `qa.quality_gate.v1.schema.json`) matching `data-model.md` exact fields and enums in `qualityos-core/src/main/resources/schemas/qa/`
- [ ] T007 [US1] Create `QaSchemaCatalog` loading and caching all 4 built-in schemas from classpath with `resolve(name, inlineJsonSchema, strict, maxRepairAttempts)` failing fast via `InvalidSchemaException` on unknown name without inline schema in `qualityos-core/src/main/java/com/qualityos/core/schema/QaSchemaCatalog.java`
- [ ] T008 [P] [US1] Implement `TC-Q03-05` positive + negative contract tests for all 4 built-in QA schemas and `TC-Q03-04` malformed/unknown schema rejection unit tests in `qualityos-core/src/test/java/com/qualityos/core/schema/QaSchemaCatalogTest.java`

---

## Phase 3: User Story 2 - Multi-Step Tool Calling + Bounded Self-Repair in ReActLoop (Priority: P1)

**Goal**: ReAct executes tools normally, validates final non-tool output, runs bounded repair audited as `STRUCTURED_OUTPUT_REPAIR` without re-running tools, and fails with `STRUCTURED_OUTPUT_INVALID` on exhaustion.
**Independent Test**: `TC-Q03-01`, `TC-Q03-02`, `TC-Q03-03` pass.

- [ ] T009 [P] [US2] Add `STRUCTURED_OUTPUT_INVALID` to `RunStopReason` and `boolean supportsStructuredOutput` to `ModelCapability` (keeping legacy constructor) in `qualityos-core/src/main/java/com/qualityos/core/run/RunStopReason.java` and `qualityos-core/src/main/java/com/qualityos/core/provider/ModelCapability.java`
- [ ] T010 [P] [US2] Add optional `OutputSchemaSpec outputSchema` to `ProviderRequest` and `Profile` (with frontmatter parsing in `AgentLoader`) in `qualityos-core/src/main/java/com/qualityos/core/provider/ProviderRequest.java`, `qualityos-core/src/main/java/com/qualityos/core/profile/Profile.java`, and `qualityos-core/src/main/java/com/qualityos/core/agent/AgentLoader.java`
- [ ] T011 [US2] Update `PromptBuilder` to append deterministic JSON Schema instructions when `outputSchema != null` and `!capability.supportsStructuredOutput()` in `qualityos-core/src/main/java/com/qualityos/core/prompt/PromptBuilder.java`
- [ ] T012 [US2] Update `ReActLoop` terminal non-tool branch to validate output via `StructuredOutputValidator`, perform up to `maxRepairAttempts` repair turns (respecting shared `maxIterations` and `deadline`, recording `recoveryAction = "STRUCTURED_OUTPUT_REPAIR"` in `LlmCallAuditEntry`, never re-dispatching tools), attach parsed `JsonNode` on success, and terminate `FAILED / STRUCTURED_OUTPUT_INVALID` on exhaustion in `qualityos-core/src/main/java/com/qualityos/core/react/ReActLoop.java`
- [ ] T013 [US2] Implement `TC-Q03-01`, `TC-Q03-02`, and `TC-Q03-03` automated tests (valid after 1 tool, repair without tool replay, exhaustion -> `FAILED / STRUCTURED_OUTPUT_INVALID`) plus 018/020/032 non-regression test in `qualityos-core/src/test/java/com/qualityos/core/react/ReActStructuredOutputTest.java`

---

## Phase 4: User Story 3 - Provider Native `response_format`, REST API & CLI (Priority: P2)

**Goal**: Native `response_format` passthrough, REST structured output response & 400 validation, CLI `--schema` + exit code.
**Independent Test**: `TC-Q03-04` (REST), `TC-Q03-06` (CLI) pass.

- [ ] T014 [P] [US3] Update `BuiltinModelCapabilities` to mark `supportsStructuredOutput = true` on OpenAI/compatible structured-output models and map `OutputSchemaSpec` to native `response_format` options inside `qualityos-provider/src/main/java/com/qualityos/provider/`
- [ ] T015 [US3] Update `SingleRunRequest`, `SingleRunOutput`, `SingleRunExitCode`, and `DefaultSingleRunService` to propagate `OutputSchemaSpec`, populate `JsonNode structuredOutput`, and map `STRUCTURED_OUTPUT_INVALID` to dedicated non-zero exit code in `qualityos-core/src/main/java/com/qualityos/core/run/`
- [ ] T016 [US3] Map `InvalidSchemaException` -> `400` in `GlobalExceptionHandler` and expose `outputSchema` request / `structuredOutput` (`JsonNode`) response & `RUN_TERMINAL` payload in `qualityos-web/src/main/java/com/qualityos/web/`
- [ ] T017 [US3] Add `--schema` flag (built-in catalog name or `.json` file path validated before Spring boot) to `RunCommand` in `qualityos-cli/src/main/java/com/qualityos/cli/command/RunCommand.java`
- [ ] T018 [P] [US3] Implement REST `400` invalid-schema test (`llm_calls` delta = 0) and structured output response test in `qualityos-web/src/test/java/com/qualityos/web/api/RunStructuredOutputApiTest.java`
- [ ] T019 [P] [US3] Implement `TC-Q03-06` CLI `--schema qa.quality_gate.v1 --output json` pass & fail exit-code test in `qualityos-cli/src/test/java/com/qualityos/cli/command/RunCommandSchemaTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [ ] T020 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures, 0 errors across all XML test reports
- [ ] T021 Write `specs/068-structured-output-contract/acceptance-report.md` and check `[x]` for Q03 in `docs/requirements/qualityos/README.md`

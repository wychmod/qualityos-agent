# Tasks: Structured Output & JSON Schema Hard Contract (PRD-Q03)

**Input**: Design documents from `specs/068-structured-output-contract/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/structured-output-api.md`

## Mandatory Execution Guardrails
- `com.networknt:json-schema-validator:3.0.0` uses Jackson 3 (`tools.jackson.*`) internally: bridge via `String` + `InputFormat.JSON` and parse validated text to Jackson 2 `com.fasterxml.jackson.databind.JsonNode`; block ALL remote/file `$ref` schemes (`http:`, `https:`, `file:`) and enforce Draft 2020-12 meta-schema validation + 64 KiB cap.
- Do NOT add `STRUCTURED_OUTPUT_INVALID` to `RunStopReason` (strictly for `COMPLETED` stops per 035); throw `StructuredOutputValidationException` -> `RunStatus.FAILED` + `terminalReason = "STRUCTURED_OUTPUT_INVALID"`.
- Keep all existing constructors on `ProviderRequest`, `ModelCapability`, `Profile` (17-arg Q02), `SingleRunRequest` (13-arg Q02), `SingleRunOutput` (18-arg Q02), `StartRunRequest` (5-arg Q02) via delegating overloads.
- Sanitize untrusted model text / schema error paths with literal `.replaceAll("[\r\n]", "_")` before logging.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and count tests from `qualityos-*/target/**/TEST-*.xml` (post-Q02 baseline: 2,464).

---

## Phase 1: Setup & Core Schema Engine (Blocking Prerequisites)

- [x] T001 Add `com.networknt:json-schema-validator` dependency (version inherited from parent POM `3.0.0`) in `qualityos-core/pom.xml`
- [x] T002 [P] Create `InvalidSchemaException` and `StructuredOutputValidationException` (`ERROR_CODE = "STRUCTURED_OUTPUT_INVALID"`, `List<String> validationErrors`) in `qualityos-core/src/main/java/com/qualityos/core/schema/`
- [x] T003 [P] Create `StructuredOutputValidationResult(boolean valid, JsonNode parsedJson, List<String> errors, boolean strippedFence)` (using `List.copyOf` in compact ctor) in `qualityos-core/src/main/java/com/qualityos/core/schema/StructuredOutputValidationResult.java`
- [x] T004 Create `StructuredOutputValidator` wrapping `json-schema-validator:3.0.0` (`SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)`, `String`/`InputFormat.JSON` -> Jackson 2 `JsonNode`, fail-closed `$ref` loader blocking `http:`/`https:`/`file:`, Draft 2020-12 meta-schema compilation check, 64 KiB cap, linear-time single outer ```` ```json ```` fence stripping when `strict == false`) in `qualityos-core/src/main/java/com/qualityos/core/schema/StructuredOutputValidator.java`
- [x] T005 Create `OutputSchemaSpec(String name, String schemaVersion, String jsonSchema, boolean strict, int maxRepairAttempts)` validating name regex `^[a-zA-Z0-9._-]{1,128}$`, `maxRepairAttempts` in `[0, 3]` (default 2), size `<= 65_536`, and compiling/meta-validating schema eagerly in `qualityos-core/src/main/java/com/qualityos/core/schema/OutputSchemaSpec.java`

---

## Phase 2: User Story 1 - Built-in QA Schema Catalog & Upfront Validation (Priority: P1) 🎯 MVP

**Goal**: 4 versioned QA JSON Schemas registered and validated; invalid schemas rejected with 0 LLM calls.
**Independent Test**: `TC-Q03-04` and `TC-Q03-05` pass.

- [x] T006 [P] [US1] Create built-in JSON Schemas (`qa.test_plan.v1.schema.json`, `qa.test_cases.v1.schema.json`, `qa.failure_triage.v1.schema.json`, `qa.quality_gate.v1.schema.json`) matching `data-model.md` exact fields and enums in `qualityos-core/src/main/resources/schemas/qa/`
- [x] T007 [US1] Create `QaSchemaCatalog` loading and caching all 4 built-in schemas from classpath with `resolve(name, inlineJsonSchema, strict, maxRepairAttempts)` failing fast via `InvalidSchemaException` on unknown name without inline schema in `qualityos-core/src/main/java/com/qualityos/core/schema/QaSchemaCatalog.java`
- [x] T008 [P] [US1] Implement `TC-Q03-05` positive + negative contract tests for all 4 built-in QA schemas and `TC-Q03-04` malformed/unknown schema rejection unit tests in `qualityos-core/src/test/java/com/qualityos/core/schema/QaSchemaCatalogTest.java`

---

## Phase 3: User Story 2 - Multi-Step Tool Calling + Bounded Self-Repair in ReActLoop (Priority: P1)

**Goal**: ReAct executes tools normally, validates final non-tool output, runs bounded repair audited as `STRUCTURED_OUTPUT_REPAIR` without re-running tools, and fails with `STRUCTURED_OUTPUT_INVALID` on exhaustion.
**Independent Test**: `TC-Q03-01`, `TC-Q03-02`, `TC-Q03-03` pass.

- [x] T009 [P] [US2] Add `RecoveryAction.STRUCTURED_OUTPUT_REPAIR`, `ProviderRecoveryCoordinator.executeModelStep(..., RecoveryAction initialAction)` overload, `RunContext` `outputSchema`/`structuredOutput` slots, `RunCoordinator.reasonOf(StructuredOutputValidationException)` + `terminalPayload` `structuredOutput`, and `ModelCapability.supportsStructuredOutput` (preserving legacy constructors & `override(...)`) in `qualityos-core/src/main/java/com/qualityos/core/`
- [x] T010 [P] [US2] Add optional `OutputSchemaSpec outputSchema` to `ProviderRequest` and `Profile` (preserving 17-arg Q02 ctor; with frontmatter parsing in `AgentLoader`) in `qualityos-core/src/main/java/com/qualityos/core/provider/ProviderRequest.java`, `qualityos-core/src/main/java/com/qualityos/core/profile/Profile.java`, and `qualityos-core/src/main/java/com/qualityos/core/agent/AgentLoader.java`
- [x] T011 [US2] Add optional `ModelCapabilityRegistry` constructor overload to `PromptBuilder` (wired via `ObjectProvider<ModelCapabilityRegistry>` in `qualityos-boot/src/main/java/com/qualityos/boot/react/ReactConfiguration.java`) to append deterministic JSON Schema instructions when effective `outputSchema != null` and `!capability.supportsStructuredOutput()` in `qualityos-core/src/main/java/com/qualityos/core/prompt/PromptBuilder.java`
- [x] T012 [US2] Update BOTH `ReActLoop.runWithReason(...)` AND `ReActLoop.runIterations(...)` terminal non-tool branches via shared helper to validate output via `StructuredOutputValidator`, keep invalid drafts & repair feedback ephemeral (never polluting `sessions.messages_json`), suppress streaming raw invalid drafts, perform up to `maxRepairAttempts` repair turns (respecting shared `maxIterations` and `deadline`, passing `RecoveryAction.STRUCTURED_OUTPUT_REPAIR` to `ProviderRecoveryCoordinator`, never re-dispatching tools), store validated `JsonNode` on `RunContext`, and throw `StructuredOutputValidationException` (`RunStatus.FAILED` / `STRUCTURED_OUTPUT_INVALID`) on exhaustion or `maxIterations` overflow in `qualityos-core/src/main/java/com/qualityos/core/react/ReActLoop.java`
- [x] T013 [US2] Implement `TC-Q03-01`, `TC-Q03-02`, and `TC-Q03-03` automated tests (valid after 1 tool, repair asserting `RecoveryAction.STRUCTURED_OUTPUT_REPAIR` & exact tool count == 1 & clean session history, exhaustion -> `RunStatus.FAILED` + `STRUCTURED_OUTPUT_INVALID` + 0 `COMPLETED` events) plus 018/020/032 combo regression (`OUTPUT_TRUNCATED` -> `CONTINUE_TRUNCATED` + structured validation) in `qualityos-core/src/test/java/com/qualityos/core/react/ReActStructuredOutputTest.java`

---

## Phase 4: User Story 3 - Provider Native `response_format`, REST API & CLI (Priority: P2)

**Goal**: Native `response_format` passthrough (sync + streaming), REST structured output response & 400 validation, CLI `--schema` + exit code 5.
**Independent Test**: `TC-Q03-04` (REST), `TC-Q03-06` (CLI) pass.

- [x] T014 [P] [US3] Update `ProvidersProperties.ModelConfig`, `ConfiguredModelCapabilityRegistry` (mark `supportsStructuredOutput = true` on OpenAI/compatible structured-output models), and `SpringAiProviderServiceImpl` to pass native `response_format` in BOTH `buildOptions(...)` (`OpenAiChatOptions` / `DashScopeResponseFormat.setJsonScheme`) AND OpenAI streaming `streamBody(...)` in `qualityos-provider/src/main/java/com/qualityos/provider/`
- [x] T015 [US3] Update `SingleRunRequest` (preserve 13-arg Q02 ctor), `SingleRunOutput` (preserve 18-arg Q02 ctor), `SingleRunError.STRUCTURED_OUTPUT_INVALID`, `SingleRunExitCode.STRUCTURED_OUTPUT_INVALID(5)`, `DefaultSingleRunService` (`errorOf`, `toOutput`, `enrich`), AND `SingleRunOutputWriter` (conditionally emit `structuredOutput` when non-null & `terminalReason` on `STRUCTURED_OUTPUT_INVALID`, keeping 13/14-field contract untouched) in `qualityos-core/src/main/java/com/qualityos/core/run/` and `qualityos-cli/src/main/java/com/qualityos/cli/run/SingleRunOutputWriter.java`
- [x] T016 [US3] Map `InvalidSchemaException` -> `400` (sanitized & bounded message) in `GlobalExceptionHandler`; extend `StartRunRequest` (`/sessions/{id}/runs/stream`, `/agents/{name}/session/runs/stream`) & `SendMessageRequest`/`ReplyView` (`/sessions/{id}/messages`), and add authenticated/project-scoped sync `POST /api/v1/runs` (calling `AccessAuthorizer.requireAuthenticated` + `ProjectScopeRequestSupport.reconcile`) returning `structuredOutput` (`JsonNode`) in `qualityos-web/src/main/java/com/qualityos/web/`
- [x] T017 [US3] Add `--schema` flag (built-in catalog name or `.json` file `<= 64 KiB`, mutually exclusive with `--resume`, validated in Stage A -> exit code `2` before Spring boot) to `RunCommand` in `qualityos-cli/src/main/java/com/qualityos/cli/command/RunCommand.java`
- [x] T018 [P] [US3] Implement REST `400` invalid-schema / external-`$ref` / header-body conflict test (`llm_calls` delta = 0) and structured output response test in `qualityos-web/src/test/java/com/qualityos/web/api/RunStructuredOutputApiTest.java`
- [x] T019 [P] [US3] Implement `TC-Q03-06` CLI `--schema qa.quality_gate.v1 --output json` pass (exit `0`, real `DefaultSingleRunService` + `ReActLoop` + `SingleRunOutputWriter`, assert `structuredOutput.verdict`) & exhaustion fail (exit `5`) & Stage-A invalid schema (exit `2`) tests in `qualityos-cli/src/test/java/com/qualityos/cli/command/RunCommandSchemaTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [x] T020 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures, 0 errors across all XML test reports
- [x] T021 Write `specs/068-structured-output-contract/acceptance-report.md` and check `[x]` for Q03 in `docs/requirements/qualityos/README.md`

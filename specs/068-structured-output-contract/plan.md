# Implementation Plan: Structured Output & JSON Schema Hard Contract (PRD-Q03)

**Branch**: `068-structured-output-contract` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

Add schema-enforced structured output across `qualityos-core`, `qualityos-provider`, `qualityos-web`, `qualityos-cli`, and `qualityos-boot` using the already-managed `com.networknt:json-schema-validator:3.0.0` library. Reuses `llm_calls.recovery_action` (V19) with **zero Flyway migrations**. Delivers 4 classpath JSON Schemas (`qa.test_plan.v1`, `qa.test_cases.v1`, `qa.failure_triage.v1`, `qa.quality_gate.v1`), bounded self-repair inside `ReActLoop`, native `response_format` passthrough in `qualityos-provider`, and `--schema` in `qos-agent run`.

## Technical Context

- **Language/Version**: JDK 21
- **Primary Dependencies**: `com.networknt:json-schema-validator:3.0.0` (already in parent `pom.xml` `<dependencyManagement>`), Jackson (`com.fasterxml.jackson.databind.JsonNode` / `ObjectMapper`), Spring AI 1.1.8 (OpenAI / DashScope options), Picocli 4.7.7
- **Storage**: No new tables or migrations (reuses `llm_calls.recovery_action` and `runs`)
- **Testing**: JUnit 5, MockMvc, headless fat JAR CLI test; `mvn -B clean verify`
- **Constraints**:
  - Do NOT enable Spring AI auto tool execution
  - `qualityos-core` keeps zero dependency on `provider` / `web` / `cli`
  - Repair turns count toward `maxIterations` and shared `deadline`
  - Sanitize raw model output / validation errors with literal `.replaceAll("[\r\n]", "_")` before logging

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I. JDK 21 + Spring Boot 3.x | PASS | Pure Java 21 + managed `json-schema-validator:3.0.0` |
| II. Self-implemented ReAct loop | PASS | Validation + bounded self-repair implemented inside `ReActLoop` |
| III. Spring AI half-only | PASS | Only uses Spring AI `ChatOptions` / `response_format` protocol translation; auto tool exec remains disabled |
| IV. Explicit Provider mapping | PASS | `supportsStructuredOutput` added to `ModelCapability` / `ConfiguredModelCapabilityRegistry` / `ProvidersProperties.ModelConfig` |
| V–VIII. Module boundaries & audit | PASS | Every repair turn audited in `llm_calls` with `recovery_action = STRUCTURED_OUTPUT_REPAIR` |
| IX. Demonstrable stories | PASS | `TC-Q03-01`..`06` cover unit, ReAct, REST, and fat JAR CLI |

## Project Structure

### Source Code (exact repository paths)

```text
qualityos-core/
├── pom.xml                                                            # MODIFY: add com.networknt:json-schema-validator dependency (version inherited from parent)
└── src/main/
    ├── resources/schemas/qa/
    │   ├── qa.test_plan.v1.schema.json                                # NEW
    │   ├── qa.test_cases.v1.schema.json                               # NEW
    │   ├── qa.failure_triage.v1.schema.json                           # NEW
    │   └── qa.quality_gate.v1.schema.json                             # NEW
    └── java/com/qualityos/core/
        ├── schema/
        │   ├── OutputSchemaSpec.java                                  # NEW immutable record + Draft 2020-12 meta-validation + 64 KiB cap
        │   ├── QaSchemaCatalog.java                                   # NEW built-in registry (4 schemas)
        │   ├── StructuredOutputValidator.java                         # NEW wrapper over networknt 3.0.0 (String/InputFormat.JSON bridge, block external $ref)
        │   ├── StructuredOutputValidationResult.java                  # NEW record(valid, jsonNode, errors, strippedFence)
        │   ├── InvalidSchemaException.java                            # NEW unchecked exception -> HTTP 400
        │   └── StructuredOutputValidationException.java               # NEW unchecked exception -> RunStatus.FAILED / terminalReason=STRUCTURED_OUTPUT_INVALID
        ├── recovery/
        │   ├── RecoveryAction.java                                    # MODIFY: add STRUCTURED_OUTPUT_REPAIR enum constant
        │   └── ProviderRecoveryCoordinator.java                       # MODIFY: add executeModelStep(..., RecoveryAction initialAction) overload
        ├── provider/
        │   ├── ModelCapability.java                                   # MODIFY: add boolean supportsStructuredOutput + override() (back-compat ctors)
        │   └── ProviderRequest.java                                   # MODIFY: add OutputSchemaSpec outputSchema (back-compat ctor)
        ├── profile/
        │   └── Profile.java                                           # MODIFY: optional OutputSchemaSpec defaultOutputSchema (preserve 17-arg Q02 ctor)
        ├── agent/
        │   └── AgentLoader.java                                       # MODIFY: parse frontmatter output_schema
        ├── prompt/
        │   └── PromptBuilder.java                                     # MODIFY: optional ModelCapabilityRegistry ctor; append schema instruction when !supportsStructuredOutput
        ├── react/
        │   └── ReActLoop.java                                         # MODIFY: BOTH runWithReason() & runIterations() terminal validation + ephemeral repair loop
        └── run/
            ├── RunContext.java                                        # MODIFY: volatile outputSchema & JsonNode structuredOutput
            ├── RunCoordinator.java                                    # MODIFY: reasonOf(StructuredOutputValidationException) + terminalPayload structuredOutput
            ├── SingleRunRequest.java / SingleRunOutput.java           # MODIFY: preserve 13-arg/18-arg Q02 ctors; add outputSchema & JsonNode structuredOutput
            ├── SingleRunError.java / DefaultSingleRunService.java     # MODIFY: add STRUCTURED_OUTPUT_INVALID error & exit code 5 mapping + enrich()
            └── SingleRunExitCode.java                                 # MODIFY: add STRUCTURED_OUTPUT_INVALID(5)

qualityos-provider/src/main/java/com/qualityos/provider/
├── ProvidersProperties.java                                           # MODIFY: ModelConfig optional Boolean supportsStructuredOutput
├── ConfiguredModelCapabilityRegistry.java                             # MODIFY: mark supportsStructuredOutput on capable models
└── SpringAiProviderServiceImpl.java                                   # MODIFY: pass response_format in BOTH buildOptions() AND OpenAI streamBody()

qualityos-boot/src/main/java/com/qualityos/boot/react/
└── ReactConfiguration.java                                            # MODIFY: inject ObjectProvider<ModelCapabilityRegistry> into PromptBuilder

qualityos-web/src/main/java/com/qualityos/web/
├── GlobalExceptionHandler.java                                        # MODIFY: InvalidSchemaException -> 400 (sanitized, bounded message)
└── api/
    ├── RunApiController.java + SessionApiController.java + dto/*      # MODIFY: extend StartRunRequest & SendMessageRequest/ReplyView; add sync POST /api/v1/runs with AccessAuthorizer + ProjectScopeRequestSupport.reconcile
    └── (RUN_TERMINAL payload carries structuredOutput JsonNode)

qualityos-cli/src/main/java/com/qualityos/cli/
├── command/RunCommand.java                                            # MODIFY: --schema <name|path> validated in Stage A (exit 2, mutually exclusive w/ --resume)
└── run/SingleRunOutputWriter.java                                     # MODIFY: conditionally emit structuredOutput (when non-null) & terminalReason (only on STRUCTURED_OUTPUT_INVALID) to preserve 13/14-field contract
```

## Ordinary-Model Execution Guardrails

1. **`json-schema-validator:3.0.0` Jackson 3 bridge & SSRF guard**: Version `3.0.0` uses Jackson 3 (`tools.jackson.databind.JsonNode`) internally while `qualityos-core` uses Jackson 2 (`com.fasterxml.jackson.databind.JsonNode`). Call `SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)` with `InputFormat.JSON` `String` inputs (NEVER expose `tools.jackson.*` in public signatures), configure a fail-closed `SchemaLoader` blocking all external `$ref` schemes (`http:`, `https:`, `file:`), enforce `jsonSchema.length() <= 65_536`, and validate every custom schema against the Draft 2020-12 meta-schema.
2. **Do NOT pollute `RunStopReason`**: Per 035 FR-003, `RunStopReason` is strictly for `COMPLETED` stops. Exhausted repair MUST throw `StructuredOutputValidationException` -> `RunCoordinator.fail(...)` -> `RunStatus.FAILED` + `terminalReason = "STRUCTURED_OUTPUT_INVALID"`.
3. **Zero broken existing constructors & CLI byte-exact contract**: Preserve ALL existing constructors (including post-Q02 17-arg `Profile`, 13-arg `SingleRunRequest`, 18-arg `SingleRunOutput`, 5-arg `StartRunRequest`, 22-arg `RunRecord`) so all **2,464+** existing tests compile and pass untouched. Keep `SingleRunOutputWriter` conditional so non-schema runs stay 13/14 fields byte-identical.
4. **No tool replay & no history pollution during repair**: Keep invalid JSON drafts and repair feedback ephemeral in memory (append only the validated final assistant message to `Session`); pass `RecoveryAction.STRUCTURED_OUTPUT_REPAIR` into `ProviderRecoveryCoordinator.executeModelStep(...)` so `ProviderAttemptContext` is not overwritten back to `NONE`; suppress streaming raw invalid JSON drafts before validation succeeds.
5. **Full verification**: Run `mvn -B spotless:apply && mvn -B clean verify` and aggregate counts from `qualityos-*/target/**/TEST-*.xml`.

## Complexity Tracking

No Constitution violations.

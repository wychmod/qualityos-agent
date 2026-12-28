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
| IV. Explicit Provider mapping | PASS | `supportsStructuredOutput` added to `ModelCapability` / `BuiltinModelCapabilities` |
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
        │   ├── OutputSchemaSpec.java                                  # NEW immutable record + validation
        │   ├── QaSchemaCatalog.java                                   # NEW built-in registry (4 schemas)
        │   ├── StructuredOutputValidator.java                         # NEW wrapper over networknt json-schema-validator 3.0.0
        │   ├── StructuredOutputValidationResult.java                  # NEW record(valid, jsonNode, errors, strippedFence)
        │   └── InvalidSchemaException.java                            # NEW unchecked exception -> HTTP 400
        ├── provider/
        │   ├── ModelCapability.java                                   # MODIFY: add boolean supportsStructuredOutput (back-compat ctor)
        │   └── ProviderRequest.java                                   # MODIFY: add OutputSchemaSpec outputSchema (back-compat ctor)
        ├── profile/
        │   └── Profile.java                                           # MODIFY: optional OutputSchemaSpec defaultOutputSchema
        ├── agent/
        │   └── AgentLoader.java                                       # MODIFY: parse frontmatter output_schema
        ├── prompt/
        │   └── PromptBuilder.java                                     # MODIFY: append schema instruction when !supportsStructuredOutput
        ├── react/
        │   └── ReActLoop.java                                         # MODIFY: terminal validation + bounded repair loop
        └── run/
            ├── RunStopReason.java                                     # MODIFY: add STRUCTURED_OUTPUT_INVALID
            ├── SingleRunRequest.java / SingleRunOutput.java           # MODIFY: schema input & JsonNode structuredOutput
            └── SingleRunExitCode.java                                 # MODIFY: add STRUCTURED_OUTPUT_INVALID exit code (e.g., 5)

qualityos-provider/src/main/java/com/qualityos/provider/
├── BuiltinModelCapabilities.java                                      # MODIFY: mark supportsStructuredOutput on capable models
└── SpringAiProviderService.java / (OpenAI/DashScope options mapper)   # MODIFY: pass ResponseFormat when supportsStructuredOutput

qualityos-web/src/main/java/com/qualityos/web/
├── GlobalExceptionHandler.java                                        # MODIFY: InvalidSchemaException -> 400
└── api/RunApiController.java + dto/*                                  # MODIFY: accept outputSchema, return structuredOutput (JsonNode)

qualityos-cli/src/main/java/com/qualityos/cli/command/
└── RunCommand.java                                                    # MODIFY: --schema <name|path>, map exit code
```

## Ordinary-Model Execution Guardrails

1. **`json-schema-validator:3.0.0` API check**: Before writing `StructuredOutputValidator.java`, inspect the exact package/classes inside `com.networknt:json-schema-validator:3.0.0` (version 3.x uses `com.networknt.schema.SchemaRegistry` / `Schema` / `InputFormat.JSON` — verify via `javap` or Maven dependency lookup rather than guessing 1.x `JsonSchemaFactory` APIs!).
2. **Jackson 2 vs Jackson 3**: Check which `ObjectMapper` package `qualityos-core` imports (`com.fasterxml.jackson.databind` vs `tools.jackson.databind`) and stay 100% consistent with existing `qualityos-core` code.
3. **Zero broken existing constructors**: Add delegating constructor overloads to `ProviderRequest`, `ModelCapability`, `Profile`, `SingleRunRequest`, and `SingleRunOutput` so all 2,449+ existing tests compile untouched.
4. **No re-execution of tools during repair**: Repair appends only a `USER` (or feedback) message containing the schema error paths and calls the provider directly inside the ReAct loop — never re-dispatches prior tool calls.
5. **Full verification**: Run `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.

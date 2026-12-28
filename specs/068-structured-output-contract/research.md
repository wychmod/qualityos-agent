# Research & Technical Decisions: PRD-Q03 (`068-structured-output-contract`)

## R-01: `com.networknt:json-schema-validator:3.0.0` Usage & SSRF Hardening
- **Decision**: Add `com.networknt:json-schema-validator` (version `3.0.0` already locked in parent `pom.xml`) to `qualityos-core/pom.xml` and wrap it behind `StructuredOutputValidator`.
- **Verified 3.0.0 Bytecode Contract**: `com.networknt.schema.SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)` -> `getSchema(String, InputFormat.JSON)` -> `schema.validate(String, InputFormat.JSON)` returning `List<com.networknt.schema.Error>` (`getInstanceLocation()` + `getMessage()`). Note `3.0.0` uses Jackson 3 (`tools.jackson.*`) internally; pass JSON as `String` + `InputFormat.JSON` and parse validated text into Jackson 2 `com.fasterxml.jackson.databind.JsonNode` in `qualityos-core`.
- **Security Hardening**: Configure a fail-closed `SchemaLoader` / `ResourceLoaders` that rejects ALL remote/file `$ref` schemes (`http:`, `https:`, `file:`, etc.), allowing only in-document `#/$defs/...` pointers. Enforce `jsonSchema.length() <= 65_536` and validate every custom schema against the Draft 2020-12 meta-schema so invalid keywords like `{"type": 12345}` fail fast with `InvalidSchemaException`.

## R-02: Native `response_format` vs Tool Calling Coexistence (Sync + Streaming)
- **Decision**:
  - When `outputSchema != null` and `ModelCapability.supportsStructuredOutput == true`: attach native `response_format` (`json_schema`) in **BOTH** `SpringAiProviderServiceImpl.buildOptions(...)` (`OpenAiChatOptions` / `DashScopeResponseFormat.setJsonScheme(...)`) **AND** `SpringAiProviderServiceImpl.streamBody(...)` (OpenAI streaming JDK `HttpClient` wire JSON, which bypasses `OpenAiChatOptions`).
  - When `supportsStructuredOutput == false` (including `MockChatModel` unless configured true in tests): `PromptBuilder` (receiving optional `ModelCapabilityRegistry` via `ReactConfiguration`) appends a concise deterministic instruction block with the JSON Schema, and `ReActLoop` enforces validation + self-repair as the universal safety net.

## R-03: Bounded Self-Repair Audit (`RecoveryAction`), Failure Termination & Budget
- **Decision**: Add `STRUCTURED_OUTPUT_REPAIR` to `com.qualityos.core.recovery.RecoveryAction` enum (persisted in `V19` `llm_calls.recovery_action`). Add an overload `ProviderRecoveryCoordinator.executeModelStep(..., RecoveryAction initialAction)` so `ProviderAttemptContext` preserves `STRUCTURED_OUTPUT_REPAIR` rather than overwriting it to `NONE`.
- **Termination Contract**: Do **NOT** add `STRUCTURED_OUTPUT_INVALID` to `RunStopReason` (which is strictly for `COMPLETED` stops per 035 FR-003). Exhausted repair (or hitting `maxIterations` while invalid) throws `StructuredOutputValidationException`, mapped by `RunCoordinator.reasonOf(...)` to `RunStatus.FAILED` + `terminalReason = "STRUCTURED_OUTPUT_INVALID"`. Keep invalid drafts ephemeral so `sessions.messages_json` is never polluted.

## R-04: Linear-Time Markdown Code Fence Handling (ReDoS-Safe)
- **Decision**: Trim outer whitespace/BOM and inspect for a **single** outer fence using linear-time index scanning (NO nested-quantifier regex; handles `\r\n` and case-insensitive ```` ```json ````; rejects multi-block prose containing inner ```` ``` ````):
  - When `strict == false` (default for built-in schemas): unwrap the single outer fence, parse & validate, and flag `strippedFence = true` in debug logs.
  - When `strict == true`: reject fenced output as invalid JSON and trigger repair asking for raw JSON only.

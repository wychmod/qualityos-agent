# Research & Technical Decisions: PRD-Q03 (`068-structured-output-contract`)

## R-01: `com.networknt:json-schema-validator:3.0.0` Usage
- **Decision**: Add `com.networknt:json-schema-validator` (version `3.0.0` already locked in parent `pom.xml`) to `qualityos-core/pom.xml` and wrap it behind `StructuredOutputValidator`.
- **Rationale**: Avoids introducing any unvetted CVE-prone dependency (passes OWASP Dependency-Check immediately) and supports Draft 2020-12 JSON Schema validation with exact JSON-pointer error paths.
- **Implementation caution**: Version `3.0.0` reorganized classes compared to `1.x`. The implementing agent MUST check the exact class signatures in the resolved jar (e.g., `SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)` or `JsonSchemaFactory` depending on 3.0.0 jar contents) via `javap` before coding.

## R-02: Native `response_format` vs Tool Calling Coexistence
- **Decision**:
  - When `outputSchema != null` and `ModelCapability.supportsStructuredOutput == true`: attach `ResponseFormat` (`JSON_SCHEMA`) in provider options when the request has no tools OR when the provider natively supports structured output + tool calls (OpenAI GPT-4o/4.1/o-series).
  - When `supportsStructuredOutput == false` (including `MockChatModel` unless configured true in tests): `PromptBuilder` appends a concise deterministic instruction block with the JSON Schema, and `ReActLoop` enforces validation + self-repair as the universal safety net.
- **Rationale**: Guarantees identical contract enforcement across OpenAI, DashScope, Ollama, and Mock providers without breaking tool calls.

## R-03: Bounded Self-Repair Audit & Budget
- **Decision**: Reuse `LlmCallAuditEntry.recoveryAction` (persisted in `V19__llm_calls_recovery.sql`) with value `"STRUCTURED_OUTPUT_REPAIR"`. Repair turns increment the ReAct iteration counter and check `deadline` before each retry.
- **Rationale**: Zero database migrations needed, full token & cost visibility per repair attempt, and mathematically guaranteed termination.

## R-04: Markdown Code Fence Handling
- **Decision**: If the raw reply starts with ```` ```json ```` or ```` ``` ```` and ends with ```` ``` ````:
  - When `strict == false` (default for built-in schemas): strip the single outer fence, parse & validate, and flag `strippedFence = true` in debug logs.
  - When `strict == true`: reject fenced output as invalid JSON and trigger repair asking for raw JSON only.
- **Rationale**: Balances pragmatic model compatibility in standard mode with strict wire compliance when callers opt into `strict: true`.

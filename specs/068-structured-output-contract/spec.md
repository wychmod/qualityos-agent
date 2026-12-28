# Feature Specification: Structured Output & JSON Schema Hard Contract

**Feature Branch**: `068-structured-output-contract`

**Created**: 2026-12-28

**Status**: Ready for Implementation

**Input**: PRD-Q03 (`docs/requirements/qualityos/Q03-structured-output-contract.md`) — Add deterministic JSON Schema structured output enforcement across `ProviderRequest`, `ReActLoop`, REST API, `AGENT.md`, and `qos-agent run`, with native `response_format` passthrough when supported, bounded self-repair retries audited in `llm_calls`, fail-closed terminal state `STRUCTURED_OUTPUT_INVALID`, and 4 built-in versioned QA schemas (`qa.test_plan.v1`, `qa.test_cases.v1`, `qa.failure_triage.v1`, `qa.quality_gate.v1`).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Built-in QA Schema Catalog & Upfront Input Validation (Priority: P1)

As a QA platform or CI pipeline caller, I want to reference built-in versioned QA JSON Schemas by name (or supply a custom JSON Schema) and have invalid schemas rejected immediately before any LLM call is made.

**Why this priority**: Validating schema definitions up front eliminates wasted tokens and establishes the shared contract catalog for all downstream QA workflows.

**Independent Test**: Validate all 4 built-in schemas against valid positive samples and invalid negative samples (missing required fields / wrong enum values), and confirm malformed custom schemas or unknown built-in schema names fail with `400` / non-zero CLI exit code with `0` LLM calls.

**Acceptance Scenarios**:

1. **Given** a caller specifies a built-in schema name (`qa.test_plan.v1`, `qa.test_cases.v1`, `qa.failure_triage.v1`, or `qa.quality_gate.v1`), **When** validated against compliant and non-compliant JSON samples, **Then** compliant samples pass and samples with missing required fields or invalid enum values fail with exact JSON path diagnostics.
2. **Given** a caller submits a syntactically corrupted JSON Schema or an unknown built-in schema name via REST API or CLI, **When** the request is accepted, **Then** it is rejected immediately (`400` / non-zero CLI exit) and `llm_calls` increases by `0`.

---

### User Story 2 - Multi-Step Tool Calling + Bounded Structured Output Self-Repair in ReActLoop (Priority: P1)

As a QA automation engineer, I want an Agent to perform normal multi-turn tool calls (reading logs, calling MCP, querying knowledge) and then deliver a schema-validated JSON final answer, automatically repairing malformed JSON within a strict retry cap without re-executing earlier tools, and failing explicitly if retries are exhausted.

**Why this priority**: Solves the core reliability problem of free-text LLM outputs breaking CI parsers and QA platforms.

**Independent Test**: Run `ReActLoop` with Mock Providers across 3 scenarios (`TC-Q03-01` valid on first try after 1 tool call, `TC-Q03-02` invalid first answer repaired on attempt 2 without re-running tools, `TC-Q03-03` invalid 3 times exhausting `maxRepairAttempts=2` and stopping with `FAILED / STRUCTURED_OUTPUT_INVALID`).

**Acceptance Scenarios**:

1. **Given** a run specifies `qa.failure_triage.v1`, **When** the model executes 1 read-only tool and then outputs valid JSON matching the schema, **Then** the run finishes `COMPLETED` with deserializable `structuredOutput` and `llm_calls = 2` (no repair turns).
2. **Given** the model's first final text misses a required field (`category`) or uses an invalid enum, **When** `ReActLoop` validates the text and sends the exact JSON path violation list back as a repair message (`maxRepairAttempts = 2`), **Then** the repair turn is audited in `llm_calls` with `recovery_action = STRUCTURED_OUTPUT_REPAIR`, prior tools are NOT re-executed, and once valid JSON arrives the run finishes `COMPLETED`.
3. **Given** the model keeps returning invalid JSON beyond `maxRepairAttempts`, **When** retries are exhausted, **Then** `ReActLoop` throws `StructuredOutputValidationException` so the run terminates as `RunStatus.FAILED` with `terminalReason = "STRUCTURED_OUTPUT_INVALID"` (without adding failure values to `RunStopReason`), includes the final validation error paths, and never emits `COMPLETED`.
4. **Given** a run does NOT specify `outputSchema`, **When** it executes, **Then** existing streaming and free-text behavior remains 100% unchanged.

---

### User Story 3 - Native `response_format` Passthrough, REST API & Headless CLI Integration (Priority: P2)

As a CI engineer integrating `qos-agent` into GitLab/GitHub Actions, I want `POST /api/v1/runs`, `AGENT.md`, and `qos-agent run --schema <name> --output json` to pass native `response_format` to capable providers (or prompt fallback otherwise), return parsed JSON in `structuredOutput`, and return a dedicated non-zero exit code when schema validation fails.

**Why this priority**: Makes structured output directly consumable by CI scripts (`jq`), `qualityos-hub`, and downstream Q07 workflows.

**Independent Test**: Execute `qos-agent run --schema qa.quality_gate.v1 --output json` with a headless fat JAR; verify exit code `0` and parseable `structuredOutput.verdict` on valid output, and dedicated non-zero exit code when repair attempts are exhausted.

**Acceptance Scenarios**:

1. **Given** a provider with `ModelCapability.supportsStructuredOutput = true`, **When** a structured-output synthesis turn runs, **Then** the provider adapter sends native `response_format: { type: "json_schema", ... }`; when `supportsStructuredOutput = false`, `PromptBuilder` appends deterministic schema instructions instead.
2. **Given** `qos-agent run --schema qa.quality_gate.v1 --output json` runs without a TTY, **When** output passes validation, **Then** exit code is `0` and stdout is pure JSON containing `structuredOutput.verdict`; when validation fails permanently, exit code is non-zero with `STRUCTURED_OUTPUT_INVALID`.

---

### Edge Cases

- What if the model wraps valid JSON inside Markdown fences (```` ```json ... ``` ````)? In non-strict mode (or configurable fence stripping), unwrap a single outer fence and validate; in `strict = true` mode, either reject fenced text or record fence-strip in audit per contract.
- What if repair retries would exceed `maxIterations` or run `deadline`? Repair turns MUST consume the shared iteration budget and respect the shared `deadline` (never looping past timeout).
- What if a model supports native `response_format` AND the request also attaches tools? Only send native `response_format` when compatible with provider tool-calling semantics (or on the final synthesis turn / compatible OpenAI strict mode) so tool calls are never broken.
- What if validation error messages contain newlines from untrusted model output? Sanitize with literal `.replaceAll("[\r\n]", "_")` before logging.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST define `OutputSchemaSpec(name, schemaVersion, jsonSchema, strict, maxRepairAttempts)` with `maxRepairAttempts` defaulting to `2` and capped at `[0, 3]`, max `jsonSchema` size `65_536` bytes, Draft 2020-12 meta-schema validation, and fail-closed blocking of external `$ref` (`http:`, `https:`, `file:`) at construction/ingress (`400` / zero LLM calls).
- **FR-002**: System MUST provide a built-in `QaSchemaCatalog` containing 4 versioned schemas: `qa.test_plan.v1`, `qa.test_cases.v1`, `qa.failure_triage.v1`, and `qa.quality_gate.v1`, resolvable by name.
- **FR-003**: `ProviderRequest` MUST accept an optional `OutputSchemaSpec` (preserving backward-compatible constructors) and `ModelCapability` MUST expose `boolean supportsStructuredOutput`.
- **FR-004**: `ReActLoop` (both `runWithReason` and `runIterations`) MUST validate final non-tool responses against `OutputSchemaSpec` using `json-schema-validator`, keep failed drafts ephemeral (not polluting `sessions.messages_json`), perform up to `maxRepairAttempts` bounded repair turns audited with `RecoveryAction.STRUCTURED_OUTPUT_REPAIR` without re-executing earlier tools, and throw `StructuredOutputValidationException` -> `RunStatus.FAILED` + `terminalReason = "STRUCTURED_OUTPUT_INVALID"` on exhaustion (never `COMPLETED`).
- **FR-005**: `qualityos-provider` (`SpringAiProviderServiceImpl` in BOTH `buildOptions` and `streamBody`) MUST pass native `response_format` when `supportsStructuredOutput == true` (safely alongside tools) and fall back to deterministic `PromptBuilder` schema instructions when `false`.
- **FR-006**: `AGENT.md` frontmatter (`output_schema`), streaming endpoints (`POST /api/v1/sessions/{id}/runs/stream`, `POST /api/v1/agents/{name}/session/runs/stream`), message endpoint (`POST /api/v1/sessions/{id}/messages`), a new authenticated/project-scoped sync `POST /api/v1/runs`, `RUN_TERMINAL` SSE event, and `qos-agent run --schema <name|file>` MUST expose `structuredOutput` as a structured JSON object (not an escaped JSON string) and return `SingleRunExitCode.STRUCTURED_OUTPUT_INVALID` (`5`) on permanent failure.
- **FR-007**: Runs without `outputSchema` MUST retain 100% unchanged streaming and free-text behavior.

### Key Entities

- **OutputSchemaSpec**: Immutable specification of expected JSON Schema, strictness, and bounded repair retry count.
- **QaSchemaCatalog**: Registry of built-in versioned QA schemas (`qa.*.v1`) backed by classpath JSON Schema resources.
- **StructuredOutputValidationResult**: Result containing parsed JSON node or exact field-path violation list.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 100% of runs with `outputSchema` that finish `COMPLETED` contain a `structuredOutput` object passing full JSON Schema validation.
- **SC-002**: 100% of malformed custom schemas or unknown built-in schema names are rejected before any LLM invocation (`0` `llm_calls`).
- **SC-003**: 100% of repairable outputs succeed within `<= maxRepairAttempts` without duplicating any prior tool invocation, and 100% of unrepairable outputs terminate as `FAILED / STRUCTURED_OUTPUT_INVALID`.
- **SC-004**: `TC-Q03-01` through `TC-Q03-06` and all existing 018/020/032 regression tests pass with `0` failures.

## Assumptions

- No new database tables or Flyway migrations are required; `llm_calls.recovery_action` (introduced in `V19__llm_calls_recovery.sql`) and existing `runs` / `RUN_TERMINAL` payloads carry repair audit and structured output metadata.
- `com.networknt:json-schema-validator:3.0.0` is already managed in the parent `pom.xml`.

# Data Model: PRD-Q03 (`068-structured-output-contract`)

## 1. Domain Records & Enums (`qualityos-core`)

### `OutputSchemaSpec` (`com.qualityos.core.schema.OutputSchemaSpec`)
- `String name`: non-blank, regex `^[a-zA-Z0-9._-]{1,128}$` (e.g. `qa.failure_triage.v1` or `custom`)
- `String schemaVersion`: non-blank (default `"1"`)
- `String jsonSchema`: non-blank valid Draft 2020-12 JSON Schema document, max `65_536` bytes, zero external `$ref` (`http:`/`https:`/`file:`), meta-validated & compiled at construction (any violation throws `InvalidSchemaException`)
- `boolean strict`: default `false`
- `int maxRepairAttempts`: default `2`, range `[0, 3]` (out-of-range throws `InvalidSchemaException`)

### `StructuredOutputValidationResult` (`com.qualityos.core.schema.StructuredOutputValidationResult`)
- `boolean valid`
- `JsonNode parsedJson` (non-null iff `valid == true`)
- `List<String> errors` (each formatted as `<jsonPath>: <message>`, `List.copyOf` in compact ctor, empty iff `valid == true`)
- `boolean strippedFence`

### Failure Termination & Audit Additions (Do NOT Modify `RunStopReason`)
- `StructuredOutputValidationException` (`com.qualityos.core.schema`): unchecked exception carrying `ERROR_CODE = "STRUCTURED_OUTPUT_INVALID"` and `List<String> validationErrors`; mapped by `RunCoordinator.reasonOf(Throwable)` to `RunStatus.FAILED` + `terminalReason = "STRUCTURED_OUTPUT_INVALID"`.
- `RecoveryAction.STRUCTURED_OUTPUT_REPAIR` (`com.qualityos.core.recovery.RecoveryAction`): enum constant persisted to `llm_calls.recovery_action` (V19).
- `SingleRunError.STRUCTURED_OUTPUT_INVALID = "STRUCTURED_OUTPUT_INVALID"`.
- `SingleRunExitCode.STRUCTURED_OUTPUT_INVALID(5)` (existing codes are `0, 1, 2, 3, 124, 130`; `5` is free and documented as dedicated structured-output failure exit code).

### `ModelCapability` & `RunContext` Additions
- `ModelCapability`: `boolean supportsStructuredOutput` (default `false` in legacy constructor overloads; also update `override(...)`).
- `RunContext`: `volatile OutputSchemaSpec outputSchema` and `volatile JsonNode structuredOutput` (automatically propagated via 7-slot `RuntimeContextSnapshot`).

## 2. Built-in QA JSON Schemas (Draft 2020-12, `additionalProperties: false` on root)

### `qa.test_plan.v1` (`schemas/qa/qa.test_plan.v1.schema.json`)
Required root properties:
- `title` (string, minLength 1)
- `scope` (array of non-empty strings, minItems 1)
- `risks` (array of `{id: string, severity: enum[P0,P1,P2,P3], description: string, mitigation: string}`)
- `preconditions` (array of strings)
- `scenarios` (array of `{id: string, title: string, priority: enum[P0,P1,P2,P3], testType: enum[UNIT,API,UI,E2E,PERF,SECURITY,CHAOS], objective: string}`, minItems 1)

### `qa.test_cases.v1` (`schemas/qa/qa.test_cases.v1.schema.json`)
Required root properties:
- `suiteName` (string, minLength 1)
- `cases` (array, minItems 1) of:
  - `id` (string, minLength 1)
  - `title` (string, minLength 1)
  - `priority` (enum `P0 | P1 | P2 | P3`)
  - `preconditions` (array of strings)
  - `steps` (array of `{stepNo: integer >= 1, action: string, expectedAssertion: string}`, minItems 1)
  - `tags` (array of strings)

### `qa.failure_triage.v1` (`schemas/qa/qa.failure_triage.v1.schema.json`)
Required root properties:
- `category` (enum `PRODUCT_BUG | TEST_SCRIPT_DRIFT | ENV_FLAKY | DATA_ISSUE`)
- `confidence` (number, minimum 0.0, maximum 1.0)
- `summary` (string, minLength 1)
- `rootCauseEvidence` (array of `{source: string, excerpt: string}`, minItems 1)
- `recommendedAction` (enum `CREATE_BUG | AUTO_HEAL_TEST | RERUN_JOB | FIX_TEST_DATA | ESCALATE_HUMAN`)

### `qa.quality_gate.v1` (`schemas/qa/qa.quality_gate.v1.schema.json`)
Required root properties:
- `verdict` (enum `PASS | WARN | BLOCK`)
- `summary` (string, minLength 1)
- `blockers` (array of `{id: string, severity: enum[CRITICAL,HIGH,MEDIUM,LOW], message: string, evidenceRef: string}`)
- `metrics` (object with optional `passRate` [0..1], `lineCoverage` [0..1], `failedCount` integer >= 0)
- `evidenceRefs` (array of strings)

## 3. Database Impact
- **None** (no Flyway migration). Repair turns use existing `llm_calls.recovery_action = 'STRUCTURED_OUTPUT_REPAIR'` (added in V19).

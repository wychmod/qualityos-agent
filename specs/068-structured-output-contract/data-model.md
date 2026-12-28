# Data Model: PRD-Q03 (`068-structured-output-contract`)

## 1. Domain Records & Enums (`qualityos-core`)

### `OutputSchemaSpec` (`com.qualityos.core.schema.OutputSchemaSpec`)
- `String name`: non-blank, regex `^[a-zA-Z0-9._-]{1,128}$` (e.g. `qa.failure_triage.v1` or `custom`)
- `String schemaVersion`: non-blank (default `"1"`)
- `String jsonSchema`: non-blank valid JSON Schema document (compiled & validated at construction; invalid JSON or invalid schema throws `InvalidSchemaException`)
- `boolean strict`: default `false`
- `int maxRepairAttempts`: default `2`, range `[0, 3]` (out-of-range throws `InvalidSchemaException`)

### `StructuredOutputValidationResult` (`com.qualityos.core.schema.StructuredOutputValidationResult`)
- `boolean valid`
- `JsonNode parsedJson` (non-null iff `valid == true`)
- `List<String> errors` (each formatted as `<jsonPath>: <message>`, unmodifiable, empty iff `valid == true`)
- `boolean strippedFence`

### `RunStopReason` Addition
- `STRUCTURED_OUTPUT_INVALID`: Terminal stop reason when `repairAttempt > maxRepairAttempts` and output still violates `OutputSchemaSpec`.

### `SingleRunExitCode` Addition
- `STRUCTURED_OUTPUT_INVALID` -> exit code `5` (verify no collision with existing codes in `SingleRunExitCode.java`; if `5` is taken, pick the next unused positive integer and document in `acceptance-report.md`).

### `ModelCapability` Addition
- `boolean supportsStructuredOutput` (default `false` in legacy constructor overloads).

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

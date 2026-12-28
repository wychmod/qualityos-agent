# Interface Contracts: PRD-Q03 (`068-structured-output-contract`)

## 1. `AGENT.md` Frontmatter Extension

```yaml
output_schema:
  name: qa.failure_triage.v1   # built-in catalog name OR custom name (requires inline json_schema)
  strict: false                # optional, default false
  max_repair_attempts: 2       # optional, 0..3, default 2
  # json_schema: |             # required only when name is not in QaSchemaCatalog
  #   { ... }
```

## 2. REST API Contract (`POST /api/v1/runs`)

Request optional field:
```json
{
  "profile": "qa-triage",
  "message": "Analyze failed build #42",
  "outputSchema": {
    "name": "qa.failure_triage.v1",
    "strict": false,
    "maxRepairAttempts": 2
  }
}
```
- Invalid schema JSON or unknown built-in name (without inline `jsonSchema`) -> `400 Bad Request` in 5-field `ApiResponse` envelope, zero LLM calls.
- Success (`COMPLETED`) response & `RUN_TERMINAL` SSE payload include:
  - `"structuredOutput"`: parsed JSON object (NOT a JSON-encoded string)
  - `"reply"`: canonical JSON string (retained for backward compatibility)
- Exhausted repair (`FAILED`) response & `RUN_TERMINAL` SSE payload include:
  - `"status": "FAILED"`
  - `"terminalReason": "STRUCTURED_OUTPUT_INVALID"`
  - `"errorDetail"`: array/summary of final JSON Schema violation paths

## 3. CLI Contract (`qos-agent run`)

```bash
qos-agent run --agent qa-gate --message "Evaluate release" --schema qa.quality_gate.v1 --output json
qos-agent run --agent qa-gate --message "Evaluate release" --schema ./custom.schema.json --output json
```
- `--schema`: resolves built-in `QaSchemaCatalog` name first; if value ends with `.json` or points to an existing file, loads file content as custom schema (validated before Spring startup).
- On `COMPLETED`: exit code `0`, stdout JSON includes `"structuredOutput": { "verdict": "PASS", ... }`.
- On `STRUCTURED_OUTPUT_INVALID`: exit code = `SingleRunExitCode.STRUCTURED_OUTPUT_INVALID` (non-zero), stdout JSON includes `"status": "FAILED"` and `"terminalReason": "STRUCTURED_OUTPUT_INVALID"`.
- On invalid `--schema` input: immediate non-zero exit before starting runtime.

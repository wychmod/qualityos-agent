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

## 2. REST API Contract

### 2.1 Existing Streaming & Message Endpoints (Extended)
- `POST /api/v1/sessions/{id}/runs/stream` & `POST /api/v1/agents/{name}/session/runs/stream` (`StartRunRequest`): add optional `OutputSchemaRequest outputSchema` (preserving 1/3/5-arg constructors).
- `POST /api/v1/sessions/{id}/messages` (`SendMessageRequest` + `ReplyView`): add optional `OutputSchemaRequest outputSchema` and `JsonNode structuredOutput` (preserving 1-arg `ReplyView(String reply)`).

### 2.2 New Synchronous Run Endpoint (`POST /api/v1/runs`)
- Enforces `AccessAuthorizer.requireAuthenticated` (`401`), `ProjectScopeRequestSupport.reconcile(httpRequest, req.projectId(), req.env(), principal, enforced)` (`400` on header/body conflict, `403` on unauthorized scope), and `ApiConstraints.requireMessage`.
- Request:
```json
{
  "profile": "qa-triage",
  "message": "Analyze failed build #42",
  "projectId": "order",
  "env": "fat",
  "outputSchema": {
    "name": "qa.failure_triage.v1",
    "strict": false,
    "maxRepairAttempts": 2
  }
}
```
- Invalid schema JSON, external `$ref`, schema > 64 KiB, or unknown built-in name (without inline `jsonSchema`) -> `400 Bad Request` in 5-field `ApiResponse` envelope, zero LLM calls.
- Success (`COMPLETED`) response (`SyncRunView`) & `RUN_TERMINAL` SSE payload include:
  - `"structuredOutput"`: parsed JSON object (NOT a JSON-encoded string)
  - `"reply"`: canonical JSON string (retained for backward compatibility)
- Exhausted repair (`FAILED`) response & `RUN_TERMINAL` SSE payload include:
  - `"status": "FAILED"`
  - `"terminalReason": "STRUCTURED_OUTPUT_INVALID"`
  - `"errorDetail"`: array/summary of final JSON Schema violation paths (sanitized, bounded)

## 3. CLI Contract (`qos-agent run`)

```bash
qos-agent run --agent qa-gate --message "Evaluate release" --schema qa.quality_gate.v1 --output json
qos-agent run --agent qa-gate --message "Evaluate release" --schema ./custom.schema.json --output json
```
- `--schema`: validated in Stage A (zero Spring boot; mutually exclusive with `--resume`): resolves built-in `QaSchemaCatalog` name first; if value ends with `.json` or points to an existing regular file (`<= 64 KiB`), loads & compiles custom schema. Invalid input exits immediately with `SingleRunExitCode.INPUT_ERROR` (`2`).
- `SingleRunOutputWriter` conditional serialization (preserves 13-field `json` / 14-field `json2` byte-exact contract when no schema is requested):
  - On `COMPLETED` with schema: exit code `0`, stdout JSON includes `"structuredOutput": { "verdict": "PASS", ... }`.
  - On `STRUCTURED_OUTPUT_INVALID`: exit code = `SingleRunExitCode.STRUCTURED_OUTPUT_INVALID` (`5`), stdout JSON includes `"status": "FAILED"`, `"terminalReason": "STRUCTURED_OUTPUT_INVALID"`, and `"error": {"code": "STRUCTURED_OUTPUT_INVALID", ...}`.

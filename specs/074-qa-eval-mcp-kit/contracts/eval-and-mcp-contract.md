# Interface Contracts: PRD-Q09 (`074-qa-eval-mcp-kit`)

## 1. CLI Contracts

### Evaluation Gate (`qos-agent eval run`)
```bash
qos-agent eval run --dataset <datasetId> --target-agent <name> [--baseline <evalRunId>] [--judge-provider <p>] [--output json]
qos-agent eval run --dataset <datasetId> --target-workflow <name> [--baseline <evalRunId>] [--output json]
```
- Exit code `0`: `gateStatus == GATE_PASSED`
- Exit code non-zero (e.g., `6`): `gateStatus == GATE_FAILED` (passRate drop `> 0.03`, OR `forbiddenToolCount > 0`, OR avg token increase `> 0.30`, OR `JUDGE_ERROR` threshold exceeded)
- Legacy 059 `qos-agent eval --suite evals/suite-001/questions.yaml --agent <name>` remains 100% unchanged!

### MCP Contract Harness (`qos-agent mcp verify`)
```bash
qos-agent mcp verify --server <serverName> --output json
```
- Exit code `0`: `status == "PASS"` (0 contract violations)
- Exit code non-zero: `status == "FAIL"` with exact `violations[]` array (`ruleId`, `toolName`, `message`, `remediation`)

## 2. REST API Contracts (5-field `ApiResponse`)
- `POST /api/v1/eval/datasets`: Import golden dataset (JSON/YAML) with cases
- `GET /api/v1/eval/datasets`: List datasets for active `projectId`
- `POST /api/v1/eval/runs`: Trigger eval run against an Agent or Workflow (`datasetId`, `targetType: AGENT|WORKFLOW`, `targetName`, optional `baselineEvalRunId`, optional `judgeProfile`)
- `GET /api/v1/eval/runs/{evalRunId}`: Returns aggregate metrics, `gateStatus`, `gateReasons`, and per-case `results[]` with `childRunId`

## 3. QualityOS 10-Domain QA MCP Contract Summary (`docs/requirements/qualityos/MCP-CONTRACT.md`)
1. **Domains**: `ui`, `api`, `data`, `precision`, `perf`, `chaos`, `sec`, `obs`, `git`, `report`
2. **Tool Name**: `<domain>.<verb>_<noun>` (lowercase snake_case)
3. **Annotations**: Explicit `readOnlyHint`, `destructiveHint`, `idempotentHint` (unannotated treated as mutating + flagged)
4. **Error Codes**: Structured error JSON with `errorCode` in `INVALID_PARAM | AUTH_DENIED | ENV_UNAVAILABLE | TARGET_TIMEOUT | BUSINESS_ASSERTION_FAILED` (no raw stack traces)
5. **Large Payloads & Media**: Paginated cursors or artifact refs for large logs; `ImageContent` restricted to `image/png | image/jpeg | image/webp`
6. **Credentials**: `env:` or `config:` references only (0 plaintext keys)

# Interface Contracts: PRD-Q09 (`074-qa-eval-mcp-kit`)

## 1. CLI Contracts

### Evaluation Gate (`qos-agent eval run`)
```bash
qos-agent eval run --dataset <datasetId> --target-agent <name> [--baseline <evalRunId>] [--project <p>] [--env <e>] [--judge-provider <p>] [--output json]
qos-agent eval run --dataset <datasetId> --target-workflow <name> [--baseline <evalRunId>] [--project <p>] [--env <e>] [--output json]
```
- Pinned `EvalExitCode`:
  - `0`: `GATE_PASSED`
  - `1`: runtime/internal error
  - `2`: `INPUT_ERROR` (missing `--suite` on legacy root command, invalid flags, unknown dataset)
  - `4`: `GATE_FAILED` (passRate drop `> 0.03`, OR `forbiddenToolCount > 0`, OR avg token increase `> 0.30`, OR `JUDGE_ERROR` threshold exceeded)
- Legacy 059 `qos-agent eval --suite evals/suite-001/questions.yaml --agent <name>` remains 100% unchanged! (`EvalCommand.suite` removes `required = true` and validates in `EvalCommand.call()` so `eval run` parses cleanly.)

### MCP Contract Harness (`qos-agent mcp verify`)
```bash
qos-agent mcp verify --server <serverName> [--project <p>] [--env <e>] --output json
```
- Pinned `McpVerifyExitCode`:
  - `0`: `PASS` (0 contract violations)
  - `1`: `FAIL` (contract violations reported in `violations[]` with `ruleId`, `toolName`, `message`, `remediation`)
  - `2`: `INPUT_ERROR` (missing/unknown `--server` or invalid flags)
  - `3`: `CONNECT_ERROR` (MCP server unreachable / handshake failed)

## 2. REST API Contracts (`EvalApiController`, 5-field `ApiResponse`)
> All endpoints MUST enforce `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, cross-project `403` checks (`DefaultAccessAuthorizer.matchesProjectScope` for `datasetId`, `baselineEvalRunId`, `evalRunId`), and `@SuppressFBWarnings("SPRING_ENDPOINT")`.

- `POST /api/v1/eval/datasets`: Import golden dataset (JSON/YAML) with cases scoped to active `projectId`
- `GET /api/v1/eval/datasets`: List datasets for active `projectId`
- `POST /api/v1/eval/runs`: Trigger eval run against an Agent or Workflow (`datasetId`, `targetType: AGENT|WORKFLOW`, `targetName`, optional `baselineEvalRunId`, optional `judgeProfile`); `403` if `datasetId` or `baselineEvalRunId` belongs to another project
- `GET /api/v1/eval/runs/{evalRunId}`: Returns aggregate metrics, `gateStatus`, `gateReasons`, and per-case `results[]` with `childRunId`; `403` if outside caller's project scope

## 3. QualityOS 14-Domain QA MCP Contract Summary (`docs/requirements/qualityos/MCP-CONTRACT.md`)
1. **Domains**: `case` (QualityOS Hub test cases: `case.search_cases`, `case.get_case`, `case.create_draft_cases`, `case.link_execution_result`), `design` (`qualityos-design`: `design.parse_prd`, `design.verify_artifacts`), `git` (GitHub official MCP / CODING OpenAPI thin adapter: `git.get_mr_diff`, `git.get_file`, `git.get_linked_issue`, `git.create_mr`), `ui`, `api`, `data`, `precision` (`precision.analyze_diff_impact`, `precision.find_uncovered_changes`), `perf` (`perf.run_k6`, `perf.query_bottleneck`), `chaos`, `sec`, `obs`, `metrics` (`metrics.query_quality_kpi`, `metrics.get_flaky_topn`, `metrics.get_ai_roi`), `env` (`env.check_health`), `report`
2. **Tool Name**: `<domain>.<verb>_<noun>` (lowercase snake_case)
3. **Annotations**: Explicit `readOnlyHint`, `destructiveHint`, `idempotentHint` (unannotated treated as mutating + flagged)
4. **Error Codes**: Structured error JSON with `errorCode` in `INVALID_PARAM | AUTH_DENIED | ENV_UNAVAILABLE | TARGET_TIMEOUT | BUSINESS_ASSERTION_FAILED` (no raw stack traces)
5. **Large Payloads & Media**: Paginated cursors, diff truncation limits, or artifact refs for large logs/diffs; `ImageContent` restricted to `image/png | image/jpeg | image/webp`
6. **Credentials**: `env:` or `config:` references only (0 plaintext keys)

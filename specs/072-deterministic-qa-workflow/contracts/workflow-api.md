# Interface Contracts: PRD-Q07 (`072-deterministic-qa-workflow`)

## 1. Workflow YAML Schema

> Built-in templates separate **zero-clone MCP functional testcase generation** (`PR-CaseGen.yaml`: `git.*` Coding/GitHub MCP diff -> `search_qa_knowledge` -> `case.*` dedupe -> `qa.test_cases.v1` -> `case.*` draft save) from **containerized automated test script generation** (`PR-TestGen.yaml` below).

```yaml
name: PR-TestGen
version: 1
entryNode: collect_diff
budget:
  maxTimeoutSeconds: 900
  maxTotalTokens: 40000
nodes:
  - id: collect_diff
    type: DETERMINISTIC_TOOL_NODE
    toolName: shell
    toolArgs:
      executable: git
      arguments: ["diff", "--stat"]
    captureFailureAsOutput: true
  - id: plan_tests
    type: AGENT_NODE
    agentName: qa-planner
    outputSchema: qa.test_plan.v1
    promptTemplate: "Generate a test plan for diff: {{collect_diff.stdout}}"
  - id: verify_gate
    type: CONDITION_GATE_NODE
    cases:
      - when: "$.exitCode == 0"
        target: finalize_gate
    defaultTarget: auto_heal
edges:
  - from: collect_diff
    to: plan_tests
retryEdges:
  - from: verify_gate
    to: auto_heal
    condition: "$.exitCode != 0"
    maxAttempts: 2          # REQUIRED: 1..5
    rollbackWorkspaceOnExhaust: true
```

## 2. REST API Contract (5-field `ApiResponse`)
> All endpoints MUST enforce `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, `DefaultAccessAuthorizer.matchesProjectScope` (`403` on cross-project `workflowRunId`), and `@SuppressFBWarnings("SPRING_ENDPOINT")`.

- `POST /api/v1/workflows`: Register/validate custom YAML/JSON workflow definition (`checkAgentExists=true`; `400` on invalid graph/cycle/missing Agent or Schema).
- `GET /api/v1/workflows`: List built-in + project custom workflow definitions.
- `POST /api/v1/workflows/{name}/runs`: Start workflow (sync or `async: true` with optional `callbackUrl` validated via `WebhookUrlValidator` -> `403` on deny, `vars` including optional `agentOverrides`, `maxTotalTokens`, `maxTimeoutSeconds`).
- `GET /api/v1/workflow-runs?status=&workflowName=&limit=`: List project/env-scoped workflow runs for Vue `/admin/workflows` page.
- `GET /api/v1/workflow-runs/{workflowRunId}`: Returns run status, aggregated `usage`, final `output`, and ordered `nodeExecutions[]` (with `childRunId`); `403` if outside caller's project scope.
- `POST /api/v1/workflow-runs/{workflowRunId}/cancel`: Cancels in-flight nodes & child runs; marks downstream nodes `SKIPPED`; `403` if outside caller's project scope.
- `POST /api/v1/workflow-runs/{workflowRunId}/resume`: Resumes failed/cancelled run, skipping all already `SUCCEEDED` nodes; `403` if outside caller's project scope.

## 3. CLI Contract (`qos-agent workflow run`)

```bash
qos-agent workflow run <name> --vars '{"buildId":"B-1001"}' --project order --env fat --output json
```
- Stage-A `--project` / `--env` validation honors `qualityos.project.enforce-explicit` (identical to `RunCommand`).
- Pure JSON emitted ONLY on `stdout` (logs/diagnostics routed to `stderr`); injectable `WorkflowRunner` test seam in `qualityos-cli`.
- Pinned `WorkflowExitCode`:
  - `0`: `SUCCEEDED`
  - `1`: `FAILED` or `BUDGET_EXCEEDED`
  - `2`: `INPUT_ERROR` (invalid flags/JSON/unknown workflow)
  - `124`: `TIMED_OUT`
  - `130`: `CANCELLED`

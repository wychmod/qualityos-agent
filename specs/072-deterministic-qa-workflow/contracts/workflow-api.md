# Interface Contracts: PRD-Q07 (`072-deterministic-qa-workflow`)

## 1. Workflow YAML Schema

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
    toolArgs: { command: "git diff --stat" }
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

- `POST /api/v1/workflows`: Register/validate custom YAML/JSON workflow definition (`400` on invalid graph/cycle/missing ref).
- `GET /api/v1/workflows`: List built-in + project custom workflow definitions.
- `POST /api/v1/workflows/{name}/runs`: Start workflow (sync or `async: true` with optional `callbackUrl` via Q05 outbox, `vars`, `maxTotalTokens`, `maxTimeoutSeconds`).
- `GET /api/v1/workflow-runs/{workflowRunId}`: Returns run status, aggregated `usage`, final `output`, and ordered `nodeExecutions[]` (with `childRunId`).
- `POST /api/v1/workflow-runs/{workflowRunId}/cancel`: Cancels in-flight nodes & child runs; marks downstream nodes `SKIPPED`.
- `POST /api/v1/workflow-runs/{workflowRunId}/resume`: Resumes failed/cancelled run, skipping all already `SUCCEEDED` nodes.

## 3. CLI Contract

```bash
qos-agent workflow run <name> --vars '{"buildId":"B-1001"}' --project order --env fat --output json
```
- Exit code `0` on `SUCCEEDED`; non-zero on `FAILED` / `CANCELLED` / `BUDGET_EXCEEDED` / invalid args; pure JSON on stdout.

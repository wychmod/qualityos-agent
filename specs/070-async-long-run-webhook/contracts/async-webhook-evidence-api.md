# Interface Contracts: PRD-Q05 (`070-async-long-run-webhook`)

## 1. Async Run Submission (`POST /api/v1/runs/async`)
- **Auth & Project Scope**: Enforces `AccessAuthorizer.requireAuthenticated` and `ProjectScopeRequestSupport.reconcile(...)` (`400` on conflicting header/body scope, `403` on unauthorized project).
- **Required Header**: `Idempotency-Key` (1..128 ASCII chars)
- **Callback Header Allowlist**: Keys MUST match `^X-Callback-[A-Za-z0-9-]+$` (max 8 headers, value <= 256 chars, zero `\r`/`\n`); values are redacted in delivery DTOs and logs.
- **Request Body** (`outputSchema` is optional/nullable, soft integration with Q03):
  ```json
  {
    "profile": "qa-e2e",
    "message": "Run regression suite",
    "timeoutSeconds": 600,
    "maxIterations": 25,
    "callbackUrl": "https://hub.internal/webhooks/qualityos",
    "callbackHeaders": { "X-Callback-Source": "ci" },
    "externalRef": "mr-1024",
    "outputSchema": { "name": "qa.quality_gate.v1" }
  }
  ```
- **Responses (5-field `ApiResponse`)** — idempotency check (`200`/`409`) runs **before** concurrency semaphores:
  - `202 Accepted` (new run created): `{ "runId": "run_...", "status": "ACCEPTED", "projectId": "...", "env": "..." }`
  - `200 OK` (exact same `Idempotency-Key` + same canonical payload hash): returns existing `runId` & current `RunStatus`
  - `409 Conflict` (same `Idempotency-Key` + different payload hash)
  - `400 Bad Request` (missing `Idempotency-Key`, over-cap `timeoutSeconds`/`maxIterations`, disallowed `callbackHeaders`, or conflicting project scope)
  - `403 Forbidden` (unauthorized project scope or `callbackUrl` rejected by `WebhookUrlValidator` / `Sandbox.enforce(HTTP_REQUEST)`)
  - `429 Too Many Requests` (with `Retry-After` header via `AsyncRunThrottledException` when global or per-project concurrency cap is full)

## 2. Webhook Payload & Headers
- Headers:
  - `Content-Type: application/json`
  - `X-QualityOS-Delivery-Id: whd_...`
  - `X-QualityOS-Timestamp: <unix-epoch-seconds>`
  - `X-QualityOS-Signature: v1=<hmac-sha256-hex>`
- Body:
  ```json
  {
    "deliveryId": "whd_...",
    "runId": "run_...",
    "projectId": "order",
    "env": "fat",
    "externalRef": "mr-1024",
    "status": "COMPLETED",
    "terminalReason": "STOP",
    "structuredOutput": { },
    "evidenceSummary": [ { "evidenceId": "ev_...", "evidenceType": "JUNIT_XML", "sha256": "..." } ],
    "usage": { "promptTokens": 120, "completionTokens": 45 }
  }
  ```

## 3. Webhook Management API
- `GET /api/v1/webhooks/deliveries?status=&runId=`: enforces `AccessAuthorizer.requireAuthenticated` + `ProjectScopeRequestSupport.reconcile`; scoped to caller's `(projectId, env)`; NEVER exposes signing secret or raw callback header values.
- `POST /api/v1/webhooks/deliveries/{deliveryId}/replay`: enforces `AccessAuthorizer.requireAuthenticated` + `DefaultAccessAuthorizer.matchesProjectScope` (`403` on cross-project `deliveryId`); re-validates `WebhookUrlValidator` (`403` if denied); resets `DEAD_LETTER`/`FAILED_SANDBOX` delivery to `PENDING` (`attempt_count = 0`) and triggers dispatch.

## 4. Test Evidence API
- `POST /api/v1/evidences` (`multipart/form-data`): enforces `AccessAuthorizer.requireAuthenticated` + `ProjectScopeRequestSupport.reconcile` (+ `requireRunAccess` when `runId` is supplied); fields: `file`, `evidenceType` (`SCREENSHOT|PLAYWRIGHT_TRACE|JUNIT_XML|ALLURE_ZIP|LOG_BUNDLE|DIFF_REPORT`), optional `runId`, `buildId`, `caseId`. Registers both `temporary_artifacts` (`category=TEST_EVIDENCE`, `retention_mode=PERMANENT`, `source_run_id = runId != null ? runId : "evidence:" + evidenceId`) and `test_evidences`.
- `GET /api/v1/evidences?buildId=&runId=&caseId=`: enforces `AccessAuthorizer.requireAuthenticated` + `ProjectScopeRequestSupport.reconcile` (+ `requireRunAccess` when `runId` is supplied); scoped to `(projectId, env)`, returns evidence list with `sha256`, `sizeBytes`, `evidenceType`, and optional download/presigned URL.

## 5. Configuration (`application.yaml`)
> Keep existing singular prefix `qualityos.run.*` (preserving existing `default-timeout` and `subscriber-queue-capacity`).

```yaml
qualityos:
  run:
    default-timeout: 60s
    subscriber-queue-capacity: 256
    max-async-timeout-seconds: 1800
    max-iterations: 50
    heartbeat-interval-seconds: 15
    orphan-timeout-seconds: 60
    max-concurrent-async-global: 16
    max-concurrent-async-per-project: 4
  webhooks:
    signing-secret: ${QUALITYOS_WEBHOOK_SECRET:}
    max-attempts: 5
    backoff-delays: [5s, 15s, 60s, 300s, 900s]
    connect-timeout-ms: 5000
    read-timeout-ms: 15000
  evidence:
    storage-backend: local   # local | s3
    s3:
      endpoint: ${QUALITYOS_S3_ENDPOINT:}
      region: ${QUALITYOS_S3_REGION:us-east-1}
      bucket: ${QUALITYOS_S3_BUCKET:}
      access-key: ${QUALITYOS_S3_ACCESS_KEY:}
      secret-key: ${QUALITYOS_S3_SECRET_KEY:}
```

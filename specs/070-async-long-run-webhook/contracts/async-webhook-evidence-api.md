# Interface Contracts: PRD-Q05 (`070-async-long-run-webhook`)

## 1. Async Run Submission (`POST /api/v1/runs/async`)
- **Required Header**: `Idempotency-Key` (1..128 ASCII chars)
- **Request Body**:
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
- **Responses (5-field `ApiResponse`)**:
  - `202 Accepted` (new run created): `{ "runId": "run_...", "status": "QUEUED", "projectId": "...", "env": "..." }`
  - `200 OK` (exact same `Idempotency-Key` + same canonical payload hash): returns existing `runId` & status
  - `409 Conflict` (same `Idempotency-Key` + different payload hash)
  - `400 Bad Request` (missing `Idempotency-Key`, over-cap `timeoutSeconds`/`maxIterations`, disallowed `callbackHeaders`, or `callbackUrl` fails sandbox)
  - `429 Too Many Requests` (with `Retry-After` header when global or per-project concurrency cap is full)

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
- `GET /api/v1/webhooks/deliveries?status=&runId=`: scoped to caller's `(projectId, env)`; NEVER exposes signing secret.
- `POST /api/v1/webhooks/deliveries/{deliveryId}/replay`: resets `DEAD_LETTER` delivery to `PENDING` and triggers immediate dispatch.

## 4. Test Evidence API
- `POST /api/v1/evidences` (`multipart/form-data`): `file`, `evidenceType` (`SCREENSHOT|PLAYWRIGHT_TRACE|JUNIT_XML|ALLURE_ZIP|LOG_BUNDLE|DIFF_REPORT`), optional `runId`, `buildId`, `caseId`. Registers both `temporary_artifacts` (`category=TEST_EVIDENCE`, `retention_mode=PERMANENT`) and `test_evidences`.
- `GET /api/v1/evidences?buildId=&runId=&caseId=`: scoped to `(projectId, env)`, returns evidence list with `sha256`, `sizeBytes`, `evidenceType`, and optional download/presigned URL.

## 5. Configuration (`application.yaml`)
```yaml
qualityos:
  runs:
    default-timeout-seconds: 60
    max-async-timeout-seconds: 1800
    max-iterations: 50
    heartbeat-interval-seconds: 15
    orphan-timeout-seconds: 60
    max-concurrent-async-global: 16
    max-concurrent-async-per-project: 4
  webhooks:
    signing-secret: ${QUALITYOS_WEBHOOK_SECRET:}
    max-attempts: 5
    backoff-seconds: [5, 15, 60, 300, 900]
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

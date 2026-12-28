# Feature Specification: Async Long-Running Execution, Signed Webhooks & Permanent Test Evidence Archiving

**Feature Branch**: `070-async-long-run-webhook`

**Created**: 2026-12-28

**Status**: Ready for Implementation

**Input**: PRD-Q05 (`docs/requirements/qualityos/Q05-async-long-run-and-webhook.md`) — Lift the 60s / 10-iteration short-chat ceiling for enterprise QA tasks (up to configurable 1800s / 50 iterations), add idempotent `POST /api/v1/runs/async` with heartbeat watchdog & startup orphan reconciliation, transactional-outbox HMAC-SHA256 signed Webhook delivery with retry/dead-letter/replay and SSRF sandbox protection, and permanent test evidence archiving (`TEST_EVIDENCE` / `PERMANENT`, local + S3-compatible SPI) protected from 034 temporary cleanup.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Tiered Budgets, Idempotent Async Run Submission & Heartbeat Watchdog (Priority: P1)

As a CI/CD pipeline or QA hub triggering long-running test generation or self-healing jobs, I want to submit runs asynchronously with an `Idempotency-Key`, configure higher timeout (up to server cap 1800s) and iteration caps (up to 50), have concurrent storms bounded with `429 Retry-After`, and have orphaned `RUNNING` rows auto-reconciled after crashes via heartbeat expiry.

**Why this priority**: Unblocks multi-minute QA workflows without holding open synchronous HTTP connections or leaking hung session locks.

**Independent Test**: `TC-Q05-01` and `TC-Q05-04` pass — concurrent duplicate `Idempotency-Key` returns same `runId` (`202`/`200`), mismatched payload returns `409`, a 12-iteration run finishes `COMPLETED` with updated `heartbeat_at`, and stale `RUNNING` rows reconcile to `FAILED` (`terminalReason = "RESTART_INTERRUPTED"`) on startup.

**Acceptance Scenarios**:

1. **Given** a caller submits `POST /api/v1/runs/async` with `Idempotency-Key: K1` and `maxIterations = 15`, **When** the exact same key+payload is submitted twice concurrently, **Then** both receive the same `runId` (`202` and `200`), and submitting `K1` with a different payload returns `409 Conflict`.
2. **Given** a mock model runs 12 consecutive read-only tool iterations under `maxIterations = 15`, **When** it completes, **Then** the run finishes `COMPLETED` with 12 audited tool invocations and refreshed `heartbeat_at`.
3. **Given** requested `timeoutSeconds` or `maxIterations` exceeds server caps (`qualityos.run.max-async-timeout-seconds` / `qualityos.run.max-iterations`), **When** submitted, **Then** the API rejects with `400 Bad Request`.
4. **Given** a SQLite database contains a `RUNNING` row whose `heartbeat_at` is `NULL` or older than the orphan threshold, **When** startup reconciliation runs, **Then** it transitions to `FAILED` (`terminalReason = "RESTART_INTERRUPTED"`), releases the session lock, and enqueues a terminal webhook delivery if `callbackUrl` was registered.

---

### User Story 2 - Reliable HMAC-Signed Webhook Callbacks with SSRF Protection & Replay (Priority: P1)

As a QA platform integrating with `qualityos-agent`, I want exactly one transactional webhook delivery record created upon any terminal run state (`COMPLETED`/`FAILED`/`CANCELLED`/`TIMED_OUT`), signed with HMAC-SHA256, protected against SSRF (sandbox allowlist + no redirects), automatically retried with exponential backoff, and manually replayable from `DEAD_LETTER`.

**Why this priority**: Enables reliable fire-and-forget CI/Hub orchestration with cryptographic authenticity and zero silent lost callbacks.

**Independent Test**: `TC-Q05-02` and `TC-Q05-03` pass — mock HTTP receiver fails twice (503) then succeeds (200) with verified HMAC-SHA256 signature; exhausted retries enter `DEAD_LETTER` and recover via `/replay`; non-allowlisted or 302-redirecting callback URLs are blocked (`FAILED_SANDBOX`).

**Acceptance Scenarios**:

1. **Given** an async run with an allowlisted `callbackUrl` finishes in any terminal state, **When** the receiver returns `503` twice and `200` on attempt 3, **Then** the dispatcher retries automatically, sends valid `X-QualityOS-Signature` / `X-QualityOS-Timestamp` / `X-QualityOS-Delivery-Id` headers matching the exact payload bytes, and marks the delivery `DELIVERED`.
2. **Given** the receiver persistently returns `500` until max attempts are exhausted, **When** it lands in `DEAD_LETTER` and an admin calls `POST /api/v1/webhooks/deliveries/{id}/replay` after recovery, **Then** delivery succeeds and transitions to `DELIVERED`.
3. **Given** `callbackUrl` points to a non-allowlisted host or responds with `302` redirecting to an internal host, **When** validated at ingress (`403 Forbidden`) or delivery time, **Then** it is blocked without following redirects (`Redirect.NEVER`) and marked `FAILED_SANDBOX`.

---

### User Story 3 - Permanent Test Evidence Archiving & S3-Compatible Blob SPI (Priority: P2)

As a QA engineer investigating regressions, I want screenshots, Playwright traces, JUnit/Allure reports, logs, and diff reports archived permanently as `TEST_EVIDENCE` bound to `(projectId, env, runId, buildId, caseId)` across either local managed storage or S3/MinIO-compatible storage, completely immune to 034 temporary artifact cleanup.

**Why this priority**: Preserves auditable build and test-case evidence permanently without breaking 034's automatic cleanup of temporary caches.

**Independent Test**: `TC-Q05-05` and `TC-Q05-06` pass — 365-day-old `PERMANENT` `TEST_EVIDENCE` is never eligible for 034 cleanup and rejects forced cleanup submission; querying by `buildId` returns full metadata & checksums; `S3CompatibleBlobStore` passes `put/get/head/presign/delete` contract tests and fails fast without credentials.

**Acceptance Scenarios**:

1. **Given** a `TEST_EVIDENCE` artifact (`retentionMode = PERMANENT`, `buildId = B-1001`, `caseId = C-42`) with `created_at` 365 days ago, **When** 034 cleanup preview or explicit cleanup submission runs, **Then** it is never marked `ELIGIBLE` and forced deletion is rejected, while `GET /api/v1/evidences?buildId=B-1001` returns the evidence with SHA-256.
2. **Given** `S3CompatibleBlobStore` is configured against a mock S3 endpoint, **When** `put`, `get`, `head`, `presign`, and `delete` execute, **Then** payload bytes and SHA-256 match 100%; missing credentials fail fast at startup/call.

---

### Edge Cases

- What if concurrent async submissions exceed global or per-project concurrency caps? Idempotency deduplication (`200`/`409`) runs **before** semaphore acquisition; only brand-new runs exceeding concurrency caps return `429 Too Many Requests` with `Retry-After` header.
- What if webhook secret or S3 credentials are inspected in logs, diagnostics (031), or delivery list responses? Both `qualityos.webhooks.signing-secret` and `qualityos.evidence.s3.{access-key,secret-key}` are registered in `SensitiveDataSanitizer` and strictly redacted (`***`) and never persisted in plaintext inside delivery rows.
- What if callback headers include sensitive/disallowed headers like `Host` or `Authorization`? Only headers matching `^X-Callback-[A-Za-z0-9-]+$` (max 8 headers, value <= 256 chars, zero `\r`/`\n`) are permitted; others return `400`, and stored values are redacted in DTOs/logs.
- What if a cross-project caller accesses another project's `deliveryId`, `runId`, or `/evidences`? All endpoints enforce `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile(...)` (`400` header/body conflict, `403` unauthorized project), `matchesProjectScope` (`403`), and `requireRunAccess` when `runId` is specified.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST support configurable `timeoutSeconds` (default 60s, async max 1800s) and `maxIterations` (default 10, max 50) bounded by server-side caps under `qualityos.run.*`, rejecting over-cap requests with `400`, and propagating `RunContext.maxIterationsOverride` into `ReActLoop` (`runWithReason` and `runIterations`).
- **FR-002**: System MUST expose `POST /api/v1/runs/async` requiring `Idempotency-Key` (evaluating idempotency `200`/`409` BEFORE concurrency semaphores so replays are never throttled; brand-new runs return `202 Accepted` with `RunStatus.ACCEPTED`, or `429` + `Retry-After` when full), periodic `runs.heartbeat_at` updates (default every 15s inside `RunCoordinator`'s watchdog loop), and startup orphan reconciliation (`heartbeat_at IS NULL OR heartbeat_at < cutoff`) to `RunStatus.FAILED` with `terminalReason = "RESTART_INTERRUPTED"`.
- **FR-003**: System MUST persist `run_webhook_deliveries` and `test_evidences` plus `runs` async/heartbeat columns via dual-track Flyway `V27__async_runs_webhooks_and_evidence.sql` (SQLite `INTEGER` epoch ms; PostgreSQL **`TIMESTAMPTZ`** for all `Instant` columns and `BIGINT` only for `size_bytes`).
- **FR-004**: Every terminal run with `callbackUrl` MUST create exactly 1 `run_webhook_deliveries` outbox row (with startup catch-up for any terminal run missing its outbox row), validate `callbackUrl` via core SPI `WebhookUrlValidator` (backed by `Sandbox.enforce(HTTP_REQUEST)` in `qualityos-boot`) both at ingress (`403 Forbidden` on deny) and pre-delivery under `ProjectContextHolder.open(new ProjectContext(delivery.projectId(), delivery.env()))` with `Redirect.NEVER` (treating any `3xx` as `FAILED_SANDBOX`) and explicit connect/read timeouts, atomically CAS-claim rows (`DISPATCHING` + lease) to prevent duplicate concurrent POSTs, sign with HMAC-SHA256 (`X-QualityOS-Signature: v1=<hex>`, `X-QualityOS-Timestamp`, `X-QualityOS-Delivery-Id`), retry with configurable `Duration` backoff (`qualityos.webhooks.backoff-delays`: `5s, 15s, 60s, 300s, 900s`) into `DEAD_LETTER`, and support `POST /api/v1/webhooks/deliveries/{id}/replay`.
- **FR-005**: System MUST extend `ArtifactCategory` with `TEST_EVIDENCE` (plus `isPermanentOnly()` and `ArtifactCategory.temporaryCategories()`) and add `ArtifactRetentionMode.PERMANENT`, guaranteeing 034 cleanup preview (`ArtifactRetentionPolicy.evaluate`) and execution (`DefaultArtifactCleanupServiceImpl.submit`, rejected up front before `store.createRun` with `409 ArtifactConflictException`) NEVER delete `PERMANENT` evidence.
- **FR-006**: System MUST provide `ArtifactBlobStore` SPI with `LocalManagedBlobStore` (default) and `S3CompatibleBlobStore` (SigV4 over JDK `HttpClient`, fail-fast on missing credentials), plus `POST/GET /api/v1/evidences` queryable by `buildId`, `runId`, and `caseId` (using sentinel `source_run_id = "evidence:" + evidenceId` in `temporary_artifacts` when `runId` is omitted).
- **FR-007**: All new endpoints (`POST /api/v1/runs/async`, `/api/v1/webhooks/deliveries*`, `/api/v1/evidences`) MUST enforce `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile(...)`, project-scope ownership checks (`403`), and `requireRunAccess` when `runId` is provided.

### Key Entities

- **AsyncRunRecord**: Extended `runs` row with `idempotency_key`, `request_hash`, `callback_url`, `external_ref`, `heartbeat_at`, `timeout_seconds`, `max_iterations` (reusing existing `RunStatus.ACCEPTED` / `RUNNING` / `COMPLETED` / `FAILED` / `CANCELLED` / `TIMED_OUT`).
- **WebhookDelivery**: Outbox delivery record tracking status (`PENDING | DISPATCHING | DELIVERED | RETRYING | DEAD_LETTER | FAILED_SANDBOX`), attempt count, `next_retry_at`, and last HTTP status/error.
- **TestEvidence**: Permanent QA evidence record linking unique `artifact_id` to `(project_id, env, run_id, build_id, case_id, evidence_type, sha256, storage_backend, blob_key)`.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Async runs exceed 10 iterations and 60s safely under server caps while duplicate/conflicting idempotency keys enforce exact `202`/`200`/`409` semantics.
- **SC-002**: 100% of terminal runs produce exactly 1 webhook delivery record; HMAC verification succeeds on receiver; SSRF/302 redirects are blocked with `0` followed hops.
- **SC-003**: `0` `PERMANENT` `TEST_EVIDENCE` artifacts can be marked eligible or deleted by 034 cleanup regardless of age.
- **SC-004**: `TC-Q05-01` through `TC-Q05-06`, 018 SSE regressions, and 034 artifact cleanup regressions pass with `0` failures.

## Assumptions

- Depends on Q02 (`067`) for `(projectId, env)` scoping, `AccessAuthorizer`, and sandbox rules.
- Soft integration with Q03 (`068`): `outputSchema` / `structuredOutput` fields on async run requests and webhook payloads are optional/nullable so Q05 can execute independently or attach structured output when Q03 is present.
- Flyway version is **V27** (`V27__async_runs_webhooks_and_evidence.sql`).
- `S3CompatibleBlobStore` uses JDK 21 `java.net.http.HttpClient` + lightweight AWS SigV4 signing (no heavy AWS SDK v2 dependency required, keeping fat JAR lean and CVE-free).

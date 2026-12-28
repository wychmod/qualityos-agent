# Implementation Plan: Async Long-Running Execution, Signed Webhooks & Permanent Test Evidence (PRD-Q05)

**Branch**: `070-async-long-run-webhook` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

Extend the run coordinator, startup reconciler, and 034 artifact subsystem with:
1. Tiered timeout & iteration budgets + idempotent `POST /api/v1/runs/async` backed by bounded virtual threads, per-project concurrency semaphores (`429 Retry-After`), 15s `heartbeat_at` updates, and orphan startup reconciliation (`RunStartupReconciler`).
2. Transactional Outbox `run_webhook_deliveries` (Flyway **V27**) with dual-stage sandbox SSRF check, `HttpClient.Redirect.NEVER`, HMAC-SHA256 headers, configurable exponential backoff to `DEAD_LETTER`, and `/replay`.
3. `ArtifactCategory.TEST_EVIDENCE` + `ArtifactRetentionMode.PERMANENT` immune to 034 cleanup, `ArtifactBlobStore` SPI (`LocalManagedBlobStore` + pure-JDK SigV4 `S3CompatibleBlobStore`), and `test_evidences` table + REST query API.

## Technical Context

- **Language/Version**: JDK 21 (Virtual Threads, `java.net.http.HttpClient`, `javax.crypto.Mac` HmacSHA256)
- **Primary Dependencies**: Spring Boot 3.5.16, Spring Data JPA, Flyway (dual-track V27) — **ZERO new external Maven dependencies**
- **Storage**: SQLite & PostgreSQL (`V27__async_runs_webhooks_and_evidence.sql`) + Local / S3-compatible object storage
- **Testing**: JUnit 5, JDK `com.sun.net.httpserver.HttpServer` for local webhook & mock S3 tests; `mvn -B clean verify`
- **Constraints**:
  - ZERO `synchronized` around HTTP / DB / file I/O (use `ReentrantLock` / `Semaphore`)
  - ZERO second `TaskDecorator`; propagate `RuntimeContextSnapshot` explicitly on async run & webhook worker threads
  - Webhook HTTP client MUST use `HttpClient.Redirect.NEVER`, explicit connect timeout (e.g. 5s) and request timeout (e.g. 15s)
  - Webhook secret MUST be redacted in logs, diagnostics, and API DTOs

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–III. JDK 21 / ReAct / Spring AI | PASS | Pure JDK 21 virtual threads & `HttpClient`, zero external broker |
| IV–VI. Provider / Tool / Audit | PASS | All async runs, tool calls, and webhook deliveries persisted in SQLite/PostgreSQL |
| VII. Sandbox first | PASS | `callbackUrl` checked by `Sandbox.enforce(HTTP_REQUEST)` at ingress and before each delivery |
| VIII. Dependency inversion | PASS | `ArtifactBlobStore`, `WebhookDeliveryStore`, `TestEvidenceStore` SPIs in `qualityos-core` |
| IX. Demonstrable stories | PASS | `TC-Q05-01`..`06` cover every flow deterministically |

## Project Structure

```text
qualityos-core/src/main/java/com/qualityos/core/
├── run/
│   ├── RunBudgetPolicy.java                       # NEW caps: sync/async timeoutSeconds, maxIterations
│   ├── AsyncRunRequest.java / AsyncRunSubmitResult.java # NEW
│   └── RunRecord.java                             # MODIFY: add idempotencyKey, requestHash, callbackUrl, externalRef, heartbeatAt, timeoutSeconds, maxIterations
├── webhook/
│   ├── WebhookDelivery.java                       # NEW immutable record
│   ├── WebhookDeliveryStatus.java                 # NEW PENDING, RETRYING, DELIVERED, DEAD_LETTER, FAILED_SANDBOX
│   ├── WebhookDeliveryStore.java                  # NEW SPI
│   ├── WebhookSigner.java                         # NEW HMAC-SHA256 signer ("t=<epoch>,v1=<hex>")
│   └── WebhookDispatcher.java                     # NEW outbox worker (Redirect.NEVER + Sandbox check + backoff)
└── artifact/
    ├── ArtifactCategory.java                      # MODIFY: add TEST_EVIDENCE
    ├── ArtifactRetentionMode.java                 # NEW TEMPORARY, PERMANENT
    ├── DefaultArtifactCleanupServiceImpl.java     # MODIFY: hard-exclude PERMANENT from preview & cleanup
    ├── ArtifactBlobStore.java                     # NEW SPI (put, get, head, presign, delete)
    ├── EvidenceType.java                          # NEW SCREENSHOT, PLAYWRIGHT_TRACE, JUNIT_XML, ALLURE_ZIP, LOG_BUNDLE, DIFF_REPORT
    ├── TestEvidence.java                          # NEW record
    └── TestEvidenceStore.java                     # NEW SPI

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V27__async_runs_webhooks_and_evidence.sql      # NEW
│   └── postgresql/V27__async_runs_webhooks_and_evidence.sql  # NEW
└── java/com/qualityos/storage/
    ├── webhook/WebhookDeliveryEntity.java / WebhookDeliveryRepository.java / JpaWebhookDeliveryStore.java
    └── artifact/
        ├── TestEvidenceEntity.java / TestEvidenceRepository.java / JpaTestEvidenceStore.java
        ├── LocalManagedBlobStore.java             # NEW local managed implementation
        └── S3CompatibleBlobStore.java             # NEW JDK HttpClient + AWS SigV4 implementation

qualityos-web/src/main/java/com/qualityos/web/api/
├── RunApiController.java                          # MODIFY: POST /api/v1/runs/async (202/200/409/429)
├── WebhookDeliveryApiController.java              # NEW GET /api/v1/webhooks/deliveries, POST .../replay
└── TestEvidenceApiController.java                 # NEW POST/GET /api/v1/evidences

qualityos-boot/src/main/
├── resources/application.yaml                     # MODIFY: qualityos.runs.*, qualityos.webhooks.*, qualityos.evidence.*
└── java/com/qualityos/boot/run/
    ├── RunProperties.java                         # MODIFY: async caps, heartbeat interval, concurrency limits
    └── RunStartupReconciler.java                  # MODIFY: reconcile stale heartbeat_at -> ABORTED(RESTART_INTERRUPTED) + enqueue webhook
```

## Ordinary-Model Execution Guardrails

1. **Zero `Thread.sleep` flakiness in tests**: Make webhook backoff schedule (`qualityos.webhooks.backoff-millis`) and heartbeat interval configurable so `TC-Q05-02` and `TC-Q05-04` run in milliseconds using injectable `Clock` or short intervals (e.g. `10ms, 20ms, 50ms`).
2. **Idempotency race safety**: Back `idempotency_key` with a DB unique index `(project_id, env, idempotency_key)` so concurrent submissions resolve atomically without relying on in-memory maps.
3. **Pure JDK SigV4 for `S3CompatibleBlobStore`**: Implement AWS Signature Version 4 (HMAC-SHA256 + SHA-256 payload hash) using JDK `MessageDigest` and `javax.crypto.Mac` — do NOT add AWS SDK jars (avoids dependency bloat and OWASP CVEs).
4. **034 Protection**: In `DefaultArtifactCleanupServiceImpl`, reject ANY artifact whose `retentionMode == PERMANENT` or `category == TEST_EVIDENCE` in BOTH preview filtering and submit validation (`ArtifactConflictException`).
5. **Verification**: `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.

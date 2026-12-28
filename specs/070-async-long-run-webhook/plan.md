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
  - **ArchUnit (`core -> tool` forbidden)**: `WebhookDispatcher` in `qualityos-core` MUST NOT depend on `com.qualityos.tool.sandbox.Sandbox`; define core SPI `com.qualityos.core.webhook.WebhookUrlValidator` (`void validate(String url)` throwing `WebhookSandboxDeniedException`) and wire `url -> sandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, url))` in `qualityos-boot`
  - Webhook HTTP client MUST use `HttpClient.Redirect.NEVER` (treating any `3xx` response as `FAILED_SANDBOX`), explicit connect timeout (e.g. 5s) and request timeout (e.g. 15s)
  - Register `qualityos.webhooks.signing-secret` and `qualityos.evidence.s3.{access-key,secret-key}` into `RunConfiguration.sensitiveDataSanitizer(...)`; redact in logs, diagnostics, and API DTOs
  - PostgreSQL V27 `Instant` columns MUST use `TIMESTAMPTZ` (NEVER `BIGINT`) matching `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–III. JDK 21 / ReAct / Spring AI | PASS | Pure JDK 21 virtual threads & `HttpClient`, zero external broker |
| IV–VI. Provider / Tool / Audit | PASS | All async runs, tool calls, and webhook deliveries persisted in SQLite/PostgreSQL |
| VII. Sandbox first | PASS | `callbackUrl` checked via `WebhookUrlValidator` -> `Sandbox.enforce(HTTP_REQUEST)` at ingress (`403`) and before each delivery |
| VIII. Dependency inversion | PASS | `WebhookUrlValidator`, `ArtifactBlobStore`, `WebhookDeliveryStore`, `TestEvidenceStore` SPIs in `qualityos-core` (zero `core -> tool` imports) |
| IX. Demonstrable stories | PASS | `TC-Q05-01`..`06` cover every flow deterministically |

## Project Structure

```text
qualityos-core/src/main/java/com/qualityos/core/
├── loop/
│   └── ReActLoop.java                             # MODIFY: read RunContext.maxIterationsOverride in runWithReason & runIterations
├── run/
│   ├── RunBudgetPolicy.java                       # NEW caps: sync/async timeoutSeconds, maxIterations
│   ├── RunContext.java                            # MODIFY: add Integer maxIterationsOverride (preserve existing factory/ctors)
│   ├── RunStore.java                              # MODIFY: add default methods reconcileOrphanedRunsReturningRecords & touchHeartbeat (compat with 14 test stubs)
│   ├── AsyncRunRequest.java / AsyncRunSubmitResult.java # NEW
│   ├── AsyncRunThrottledException.java            # NEW -> mapped to 429 + Retry-After in GlobalExceptionHandler
│   └── RunRecord.java                             # MODIFY: add idempotencyKey, requestHash, callbackUrl, externalRef, heartbeatAt, timeoutSeconds, maxIterations (keep compat ctor)
├── webhook/
│   ├── WebhookDelivery.java                       # NEW immutable record
│   ├── WebhookDeliveryStatus.java                 # NEW PENDING, DISPATCHING, RETRYING, DELIVERED, DEAD_LETTER, FAILED_SANDBOX
│   ├── WebhookDeliveryStore.java                  # NEW SPI (with atomic CAS claimDueDeliveries)
│   ├── WebhookUrlValidator.java                   # NEW SPI (wired to Sandbox.enforce(HTTP_REQUEST) in boot)
│   ├── WebhookSandboxDeniedException.java         # NEW -> mapped to 403 in GlobalExceptionHandler
│   ├── WebhookSigner.java                         # NEW HMAC-SHA256 signer (X-QualityOS-Timestamp + X-QualityOS-Signature: v1=<hex>)
│   └── WebhookDispatcher.java                     # NEW outbox worker (CAS claim + ProjectContextHolder.open + Redirect.NEVER + WebhookUrlValidator + backoff)
└── artifact/
    ├── ArtifactCategory.java                      # MODIFY: add TEST_EVIDENCE, isPermanentOnly(), temporaryCategories()
    ├── ArtifactRetentionMode.java                 # NEW TEMPORARY, PERMANENT
    ├── TemporaryArtifact.java                     # MODIFY: add retentionMode (keep 18-arg compat ctor)
    ├── ArtifactRetentionPolicy.java               # MODIFY: hard-exclude PERMANENT / TEST_EVIDENCE in evaluate(...)
    ├── DefaultArtifactCleanupServiceImpl.java     # MODIFY: reject PERMANENT/TEST_EVIDENCE up front in submit(...) BEFORE store.createRun (409 ArtifactConflictException)
    ├── ArtifactBlobStore.java                     # NEW SPI (put, get, head, presign, delete)
    ├── EvidenceType.java                          # NEW SCREENSHOT, PLAYWRIGHT_TRACE, JUNIT_XML, ALLURE_ZIP, LOG_BUNDLE, DIFF_REPORT
    ├── TestEvidence.java                          # NEW record
    └── TestEvidenceStore.java                     # NEW SPI

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V27__async_runs_webhooks_and_evidence.sql      # NEW
│   └── postgresql/V27__async_runs_webhooks_and_evidence.sql  # NEW (TIMESTAMPTZ for Instant cols)
└── java/com/qualityos/storage/
    ├── webhook/WebhookDeliveryEntity.java / WebhookDeliveryRepository.java / JpaWebhookDeliveryStore.java
    └── artifact/
        ├── TestEvidenceEntity.java / TestEvidenceRepository.java / JpaTestEvidenceStore.java
        ├── LocalManagedBlobStore.java             # NEW local managed implementation
        └── S3CompatibleBlobStore.java             # NEW JDK HttpClient + AWS SigV4 implementation

qualityos-web/src/main/java/com/qualityos/web/
├── common/GlobalExceptionHandler.java             # MODIFY: map AsyncRunThrottledException -> 429 (+ Retry-After) & WebhookSandboxDeniedException -> 403
└── api/
    ├── RunApiController.java                      # MODIFY: POST /api/v1/runs/async (202/200/403/409/429 + AccessAuthorizer + ProjectScopeRequestSupport)
    ├── WebhookDeliveryApiController.java          # NEW GET /api/v1/webhooks/deliveries, POST .../replay (AccessAuthorizer + matchesProjectScope)
    └── TestEvidenceApiController.java             # NEW POST/GET /api/v1/evidences (AccessAuthorizer + ProjectScopeRequestSupport + requireRunAccess)

qualityos-boot/src/main/
├── resources/application.yaml                     # MODIFY: qualityos.run.* (singular!), qualityos.webhooks.*, qualityos.evidence.*
└── java/com/qualityos/boot/run/
    ├── RunConfiguration.java                      # MODIFY: wire WebhookUrlValidator -> Sandbox, register webhook/S3 secrets in SensitiveDataSanitizer, wire ArtifactBlobStore
    ├── RunProperties.java                         # MODIFY: preserve default-timeout & subscriber-queue-capacity; add async caps, heartbeat, concurrency via @ConstructorBinding/@DefaultValue
    └── RunStartupReconciler.java                  # MODIFY: reconcile heartbeat_at IS NULL OR heartbeat_at < cutoff -> FAILED(RESTART_INTERRUPTED) + catch up missing outbox rows
```

## Ordinary-Model Execution Guardrails

1. **Zero `Thread.sleep` flakiness in tests**: Make webhook backoff schedule (`List<Duration> backoffDelays` via `qualityos.webhooks.backoff-delays`, e.g. `10ms, 20ms, 50ms` in tests) and heartbeat interval configurable using injectable `Clock`.
2. **Idempotency race safety & semaphore ordering**: Back `idempotency_key` with DB unique index `(project_id, env, idempotency_key)` and evaluate idempotency (`200`/`409`) **BEFORE** acquiring global/per-project concurrency semaphores so idempotent replays never receive `429`.
3. **Pure JDK SigV4 for `S3CompatibleBlobStore`**: Implement AWS Signature Version 4 (HMAC-SHA256 + SHA-256 payload hash) using JDK `MessageDigest` and `javax.crypto.Mac` — do NOT add AWS SDK jars (avoids dependency bloat and OWASP CVEs).
4. **034 Protection & Test Compat**: In `ArtifactRetentionPolicy.evaluate` AND up front in `DefaultArtifactCleanupServiceImpl.submit` (before `store.createRun`), reject ANY artifact with `retentionMode == PERMANENT` or `category == TEST_EVIDENCE` (`ArtifactConflictException`, 409). Update `ArtifactRetentionIT.java` (L174, L231) to iterate `ArtifactCategory.temporaryCategories()`.
5. **ReActLoop & RunStore Compat**: Wire `RunContext.maxIterationsOverride` into `ReActLoop.runWithReason` & `runIterations`; make new `RunStore` methods `default` so existing 14 test stubs compile without edits.
6. **Outbox Concurrency & Catch-up**: Poller MUST atomically CAS-claim rows (`PENDING|RETRYING` -> `DISPATCHING` with lease) before HTTP POST, open `ProjectContextHolder` for the delivery's `(projectId, env)`, and `RunStartupReconciler` MUST catch up any terminal run with `callback_url` lacking an outbox row.
7. **Verification**: `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.

# Tasks: Async Long-Running Execution, Signed Webhooks & Permanent Test Evidence (PRD-Q05)

**Input**: Design documents from `specs/070-async-long-run-webhook/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/async-webhook-evidence-api.md`

## Mandatory Execution Guardrails
- ZERO `synchronized` around HTTP, DB, or file I/O; use `ReentrantLock` / `Semaphore`.
- ZERO second `TaskDecorator`; propagate `RuntimeContextSnapshot` explicitly on async run and webhook worker virtual threads.
- **ArchUnit (`core -> tool` forbidden)**: `WebhookDispatcher` in `qualityos-core` MUST use core SPI `WebhookUrlValidator` (wired to `Sandbox.enforce(HTTP_REQUEST)` in `qualityos-boot`).
- **PostgreSQL V27 `Instant` columns MUST use `TIMESTAMPTZ`** (NEVER `BIGINT`); only `size_bytes` uses `BIGINT`.
- Webhook `HttpClient` MUST set `Redirect.NEVER` (treat any `3xx` as `FAILED_SANDBOX`) and explicit connect/read timeouts; register `qualityos.webhooks.signing-secret` and `qualityos.evidence.s3.{access-key,secret-key}` in `SensitiveDataSanitizer`.
- Reuse existing `RunStatus.ACCEPTED` and `RunStatus.FAILED` (`terminalReason = "RESTART_INTERRUPTED"`); NEVER invent `QUEUED`/`ABORTED`.
- Pure JDK 21 SigV4 for `S3CompatibleBlobStore` (zero new Maven dependencies).
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Foundational Schema & Domain Models (V27)

- [x] T001 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V27__async_runs_webhooks_and_evidence.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V27__async_runs_webhooks_and_evidence.sql` (PG uses `TIMESTAMPTZ` for all `Instant` cols, `ADD COLUMN IF NOT EXISTS`, `UNIQUE(artifact_id)` + `(project_id, env, run_id)` index on `test_evidences`)
- [x] T002 [P] Create `RunBudgetPolicy`, `AsyncRunRequest`, `AsyncRunSubmitResult`, `AsyncRunThrottledException`; extend `RunRecord` (keep compat ctor), `RunContext` (`Integer maxIterationsOverride`), `RunStore` (add `default` methods `reconcileOrphanedRunsReturningRecords` and `touchHeartbeat`), and read `maxIterationsOverride` in `ReActLoop` (`runWithReason` & `runIterations`) in `qualityos-core/src/main/java/com/qualityos/core/`
- [x] T003 [P] Create `WebhookDelivery`, `WebhookDeliveryStatus` (incl. `DISPATCHING`), `WebhookDeliveryStore` (with atomic CAS claim), `WebhookUrlValidator` SPI, `WebhookSandboxDeniedException`, and `WebhookSigner` (HMAC-SHA256 `X-QualityOS-Timestamp` + `X-QualityOS-Signature: v1=<hex>`) in `qualityos-core/src/main/java/com/qualityos/core/webhook/`
- [x] T004 [P] Add `ArtifactCategory.TEST_EVIDENCE` (with `isPermanentOnly()` & `temporaryCategories()`), `ArtifactRetentionMode` (`TEMPORARY`, `PERMANENT`), `TemporaryArtifact.retentionMode` (keep 18-arg compat ctor), `EvidenceType`, `TestEvidence`, `TestEvidenceStore`, and `ArtifactBlobStore` SPI in `qualityos-core/src/main/java/com/qualityos/core/artifact/`
- [x] T005 Implement JPA entities, repositories, and stores for `WebhookDelivery` and `TestEvidence` plus updated `RunEntity` / `TemporaryArtifactEntity` columns in `qualityos-storage/src/main/java/com/qualityos/storage/`
- [x] T006 [P] Add V27 migration & unique-index test in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV27AsyncWebhookEvidenceTest.java`

---

## Phase 2: User Story 1 - Tiered Budgets, Async Submission & Heartbeat Watchdog (Priority: P1) 🎯 MVP

**Goal**: Idempotent `POST /api/v1/runs/async`, configurable caps up to 1800s / 50 iterations, concurrency semaphore (`429 Retry-After`), 15s heartbeat updates, and orphan reconciliation.
**Independent Test**: `TC-Q05-01` and `TC-Q05-04` pass.

- [x] T007 [US1] Extend singular `qualityos.run.*` (`RunProperties`, preserving `default-timeout` and `subscriber-queue-capacity` with `@ConstructorBinding`/`@DefaultValue`) and `application.yaml` with `max-async-timeout-seconds` (1800), `max-iterations` (50), `heartbeat-interval-seconds` (15), `orphan-timeout-seconds` (60), concurrency limits, `qualityos.webhooks.backoff-delays` (`List<Duration>`), and `qualityos.evidence.*`; register webhook & S3 secrets in `RunConfiguration.sensitiveDataSanitizer(...)` in `qualityos-boot/`
- [x] T008 [US1] Implement async run execution coordinator with bounded virtual threads, DB idempotency check (`200`/`409`) BEFORE global/per-project `Semaphore` (`AsyncRunThrottledException` -> `429 Retry-After`), `RuntimeContextSnapshot` + `maxIterationsOverride` propagation, `RunStatus.ACCEPTED` return on `202`, and periodic `heartbeat_at` updates inside `RunCoordinator`'s existing watchdog loop in `qualityos-core/src/main/java/com/qualityos/core/run/RunCoordinator.java`
- [x] T009 [US1] Update `RunStartupReconciler` to detect `RUNNING` runs with `heartbeat_at IS NULL OR heartbeat_at < cutoff`, converge them to `RunStatus.FAILED` (`terminalReason = "RESTART_INTERRUPTED"`), release session locks, enqueue terminal webhook outbox row if `callbackUrl` present, and catch up any terminal run with `callback_url` missing an outbox row in `qualityos-boot/src/main/java/com/qualityos/boot/run/RunStartupReconciler.java`
- [x] T010 [US1] Add `POST /api/v1/runs/async` to `RunApiController` enforcing `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, `Idempotency-Key`, budget caps (`400`), `^X-Callback-[A-Za-z0-9-]+$` header allowlist (`400`, max 8 headers, <= 256 chars, zero CR/LF), and ingress `WebhookUrlValidator` check (`403`); map `AsyncRunThrottledException` (`429` + `Retry-After`) and `WebhookSandboxDeniedException` (`403`) in `GlobalExceptionHandler` in `qualityos-web/src/main/java/com/qualityos/web/`
- [x] T011 [P] [US1] Implement `TC-Q05-01` (idempotent concurrent 202/200, conflict 409, 12-iteration completion, heartbeat updates) and `TC-Q05-04` (SQLite stale heartbeat orphan reconciliation + webhook enqueue) in `qualityos-boot/src/test/java/com/qualityos/boot/run/AsyncLongRunAndWatchdogTest.java`

---

## Phase 3: User Story 2 - Reliable HMAC-Signed Webhooks & SSRF Protection (Priority: P1)

**Goal**: Exactly-once outbox record on terminal state, HMAC-SHA256 signature, `Redirect.NEVER` + dual-stage sandbox SSRF check, exponential backoff to `DEAD_LETTER`, and `/replay`.
**Independent Test**: `TC-Q05-02` and `TC-Q05-03` pass.

- [x] T012 [US2] Wire terminal run transitions (`COMPLETED`/`FAILED`/`CANCELLED`/`TIMED_OUT`) to atomically create 1 `WebhookDelivery` outbox record (unique `run_id`) with structured output & evidence summary in `qualityos-core/src/main/java/com/qualityos/core/run/RunCoordinator.java`
- [x] T013 [US2] Implement `WebhookDispatcher` using atomic CAS claim (`DISPATCHING` + lease), explicit `ProjectContextHolder.open(new ProjectContext(delivery.projectId(), delivery.env()))`, pre-delivery `WebhookUrlValidator` check (wired to `Sandbox.enforce(HTTP_REQUEST)` in `qualityos-boot`), JDK `HttpClient` (`Redirect.NEVER` treating any `3xx` as `FAILED_SANDBOX`, explicit connect/read timeouts), `WebhookSigner` HMAC headers, `List<Duration>` backoff schedule, `DEAD_LETTER` / `FAILED_SANDBOX` transitions, and CRLF-sanitized secret-redacted logging in `qualityos-core/src/main/java/com/qualityos/core/webhook/WebhookDispatcher.java`
- [x] T014 [US2] Create `WebhookDeliveryApiController` (`GET /api/v1/webhooks/deliveries`, `POST /api/v1/webhooks/deliveries/{id}/replay`, enforcing `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, `matchesProjectScope` -> `403`, never exposing secrets or raw callback header values) in `qualityos-web/src/main/java/com/qualityos/web/api/WebhookDeliveryApiController.java`
- [x] T015 [P] [US2] Implement `TC-Q05-02` (503 x2 -> 200 HMAC-verified delivery + 500 exhausted `DEAD_LETTER` -> `/replay` -> `DELIVERED`) and `TC-Q05-03` (non-allowlisted URL + 302 redirect to internal host blocked with `FAILED_SANDBOX`) using local `HttpServer` in `qualityos-boot/src/test/java/com/qualityos/boot/webhook/WebhookDeliveryTest.java`

---

## Phase 4: User Story 3 - Permanent Test Evidence Archiving & S3-Compatible SPI (Priority: P2)

**Goal**: Permanent `TEST_EVIDENCE` immune to 034 cleanup, queryable by `buildId`/`runId`/`caseId`, backed by local or pure-JDK SigV4 S3-compatible store.
**Independent Test**: `TC-Q05-05` and `TC-Q05-06` pass; all 034 tests stay green.

- [x] T016 [US3] Harden `ArtifactRetentionPolicy.evaluate` AND `DefaultArtifactCleanupServiceImpl.submit` (rejecting up front before `store.createRun` with `409 ArtifactConflictException`) so `retentionMode == PERMANENT` or `category == TEST_EVIDENCE` is unconditionally excluded from cleanup preview and forced cleanup; update `ArtifactRetentionIT.java` (L174, L231) to iterate `ArtifactCategory.temporaryCategories()` in `qualityos-core/` and `qualityos-boot/`
- [x] T017 [P] [US3] Implement `LocalManagedBlobStore` (canonical path containment + streaming SHA-256 outside DB tx) in `qualityos-storage/src/main/java/com/qualityos/storage/artifact/LocalManagedBlobStore.java`
- [x] T018 [P] [US3] Implement `S3CompatibleBlobStore` (pure JDK `HttpClient` + AWS SigV4 `put`/`get`/`head`/`presign`/`delete`, fail-fast when credentials/endpoint missing) in `qualityos-storage/src/main/java/com/qualityos/storage/artifact/S3CompatibleBlobStore.java`
- [x] T019 [US3] Create `TestEvidenceApiController` (`POST /api/v1/evidences`, `GET /api/v1/evidences?buildId=&runId=&caseId=`, enforcing `AccessAuthorizer`, `ProjectScopeRequestSupport`, `requireRunAccess` when `runId` provided, sentinel `source_run_id = "evidence:" + evidenceId` when `runId` omitted, and `ArtifactStore.insert` for `s3:` keys) and wire blob store bean selection (`local` | `s3`) in `qualityos-web/src/main/java/com/qualityos/web/api/TestEvidenceApiController.java` and `qualityos-boot`
- [x] T020 [P] [US3] Implement `TC-Q05-05` (365-day-old `PERMANENT` `TEST_EVIDENCE` immune to 034 preview & forced cleanup + query by `buildId`) in `qualityos-boot/src/test/java/com/qualityos/boot/artifact/PermanentTestEvidenceTest.java`
- [x] T021 [P] [US3] Implement `TC-Q05-06` (`S3CompatibleBlobStore` contract test against local mock S3 `HttpServer` verifying `put/get/head/presign/delete`, SHA-256, and fail-fast missing credentials) in `qualityos-storage/src/test/java/com/qualityos/storage/artifact/S3CompatibleBlobStoreTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [x] T022 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across `TC-Q05-01`..`06`, 018, and 034 regressions
- [x] T023 Write `specs/070-async-long-run-webhook/acceptance-report.md` and check `[x]` for Q05 in `docs/requirements/qualityos/README.md`

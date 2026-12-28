# Tasks: Async Long-Running Execution, Signed Webhooks & Permanent Test Evidence (PRD-Q05)

**Input**: Design documents from `specs/070-async-long-run-webhook/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/async-webhook-evidence-api.md`

## Mandatory Execution Guardrails
- ZERO `synchronized` around HTTP, DB, or file I/O; use `ReentrantLock` / `Semaphore`.
- ZERO second `TaskDecorator`; propagate `RuntimeContextSnapshot` explicitly on async run and webhook worker virtual threads.
- Webhook `HttpClient` MUST set `Redirect.NEVER` and explicit connect/read timeouts; never log or return webhook/S3 secrets.
- Pure JDK 21 SigV4 for `S3CompatibleBlobStore` (zero new Maven dependencies).
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Foundational Schema & Domain Models (V27)

- [ ] T001 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V27__async_runs_webhooks_and_evidence.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V27__async_runs_webhooks_and_evidence.sql`
- [ ] T002 [P] Create `RunBudgetPolicy`, `AsyncRunRequest`, `AsyncRunSubmitResult` and extend `RunRecord` (`idempotencyKey`, `requestHash`, `callbackUrl`, `externalRef`, `heartbeatAt`, `timeoutSeconds`, `maxIterations`) in `qualityos-core/src/main/java/com/qualityos/core/run/`
- [ ] T003 [P] Create `WebhookDelivery`, `WebhookDeliveryStatus`, `WebhookDeliveryStore`, and `WebhookSigner` (HMAC-SHA256 `v1=<hex>`) in `qualityos-core/src/main/java/com/qualityos/core/webhook/`
- [ ] T004 [P] Add `ArtifactCategory.TEST_EVIDENCE`, `ArtifactRetentionMode` (`TEMPORARY`, `PERMANENT`), `EvidenceType`, `TestEvidence`, `TestEvidenceStore`, and `ArtifactBlobStore` SPI in `qualityos-core/src/main/java/com/qualityos/core/artifact/`
- [ ] T005 Implement JPA entities, repositories, and stores for `WebhookDelivery` and `TestEvidence` plus updated `RunEntity` / `TemporaryArtifactEntity` columns in `qualityos-storage/src/main/java/com/qualityos/storage/`
- [ ] T006 [P] Add V27 migration & unique-index test in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV27AsyncWebhookEvidenceTest.java`

---

## Phase 2: User Story 1 - Tiered Budgets, Async Submission & Heartbeat Watchdog (Priority: P1) 🎯 MVP

**Goal**: Idempotent `POST /api/v1/runs/async`, configurable caps up to 1800s / 50 iterations, concurrency semaphore (`429 Retry-After`), 15s heartbeat updates, and orphan reconciliation.
**Independent Test**: `TC-Q05-01` and `TC-Q05-04` pass.

- [ ] T007 [US1] Extend `RunProperties` and `application.yaml` with `default-timeout-seconds`, `max-async-timeout-seconds` (1800), `max-iterations` (50), `heartbeat-interval-seconds` (15), `orphan-timeout-seconds` (60), and global/per-project concurrency limits in `qualityos-boot/src/main/java/com/qualityos/boot/run/RunProperties.java` and `qualityos-boot/src/main/resources/application.yaml`
- [ ] T008 [US1] Implement async run execution coordinator with bounded virtual threads, global + per-project `Semaphore` (`429 Retry-After`), `RuntimeContextSnapshot` propagation, DB idempotency hash comparison (`202`/`200`/`409`), and periodic `heartbeat_at` updates in `qualityos-core/src/main/java/com/qualityos/core/run/RunCoordinator.java`
- [ ] T009 [US1] Update `RunStartupReconciler` to detect `RUNNING` runs with stale `heartbeat_at`, converge them to `ABORTED(RESTART_INTERRUPTED)`, release session locks, and enqueue terminal webhook outbox row if `callbackUrl` present in `qualityos-boot/src/main/java/com/qualityos/boot/run/RunStartupReconciler.java`
- [ ] T010 [US1] Add `POST /api/v1/runs/async` to `RunApiController` validating `Idempotency-Key`, budget caps (`400`), callback headers allowlist (`400`), and ingress `callbackUrl` sandbox check in `qualityos-web/src/main/java/com/qualityos/web/api/RunApiController.java`
- [ ] T011 [P] [US1] Implement `TC-Q05-01` (idempotent concurrent 202/200, conflict 409, 12-iteration completion, heartbeat updates) and `TC-Q05-04` (SQLite stale heartbeat orphan reconciliation + webhook enqueue) in `qualityos-boot/src/test/java/com/qualityos/boot/run/AsyncLongRunAndWatchdogTest.java`

---

## Phase 3: User Story 2 - Reliable HMAC-Signed Webhooks & SSRF Protection (Priority: P1)

**Goal**: Exactly-once outbox record on terminal state, HMAC-SHA256 signature, `Redirect.NEVER` + dual-stage sandbox SSRF check, exponential backoff to `DEAD_LETTER`, and `/replay`.
**Independent Test**: `TC-Q05-02` and `TC-Q05-03` pass.

- [ ] T012 [US2] Wire terminal run transitions (`COMPLETED`/`FAILED`/`CANCELLED`/`TIMED_OUT`) to atomically create 1 `WebhookDelivery` outbox record (unique `run_id`) with structured output & evidence summary in `qualityos-core/src/main/java/com/qualityos/core/run/RunCoordinator.java`
- [ ] T013 [US2] Implement `WebhookDispatcher` using JDK `HttpClient` (`Redirect.NEVER`, explicit connect/read timeouts), pre-delivery `Sandbox.enforce(HTTP_REQUEST)` check under the delivery's `ProjectContext`, `WebhookSigner` HMAC headers, exponential backoff retry schedule, `DEAD_LETTER` / `FAILED_SANDBOX` transitions, and CRLF-sanitized secret-redacted logging in `qualityos-core/src/main/java/com/qualityos/core/webhook/WebhookDispatcher.java`
- [ ] T014 [US2] Create `WebhookDeliveryApiController` (`GET /api/v1/webhooks/deliveries`, `POST /api/v1/webhooks/deliveries/{id}/replay`, scoped by `(projectId, env)`, never exposing secrets) in `qualityos-web/src/main/java/com/qualityos/web/api/WebhookDeliveryApiController.java`
- [ ] T015 [P] [US2] Implement `TC-Q05-02` (503 x2 -> 200 HMAC-verified delivery + 500 exhausted `DEAD_LETTER` -> `/replay` -> `DELIVERED`) and `TC-Q05-03` (non-allowlisted URL + 302 redirect to internal host blocked with `FAILED_SANDBOX`) using local `HttpServer` in `qualityos-boot/src/test/java/com/qualityos/boot/webhook/WebhookDeliveryTest.java`

---

## Phase 4: User Story 3 - Permanent Test Evidence Archiving & S3-Compatible SPI (Priority: P2)

**Goal**: Permanent `TEST_EVIDENCE` immune to 034 cleanup, queryable by `buildId`/`runId`/`caseId`, backed by local or pure-JDK SigV4 S3-compatible store.
**Independent Test**: `TC-Q05-05` and `TC-Q05-06` pass; all 034 tests stay green.

- [ ] T016 [US3] Harden `DefaultArtifactCleanupServiceImpl` so `retentionMode == PERMANENT` or `category == TEST_EVIDENCE` is unconditionally excluded from cleanup preview and rejected on forced cleanup submit in `qualityos-core/src/main/java/com/qualityos/core/artifact/DefaultArtifactCleanupServiceImpl.java`
- [ ] T017 [P] [US3] Implement `LocalManagedBlobStore` (canonical path containment + streaming SHA-256 outside DB tx) in `qualityos-storage/src/main/java/com/qualityos/storage/artifact/LocalManagedBlobStore.java`
- [ ] T018 [P] [US3] Implement `S3CompatibleBlobStore` (pure JDK `HttpClient` + AWS SigV4 `put`/`get`/`head`/`presign`/`delete`, fail-fast when credentials/endpoint missing) in `qualityos-storage/src/main/java/com/qualityos/storage/artifact/S3CompatibleBlobStore.java`
- [ ] T019 [US3] Create `TestEvidenceApiController` (`POST /api/v1/evidences`, `GET /api/v1/evidences?buildId=&runId=&caseId=`) and wire blob store bean selection (`local` | `s3`) in `qualityos-web/src/main/java/com/qualityos/web/api/TestEvidenceApiController.java` and `qualityos-boot`
- [ ] T020 [P] [US3] Implement `TC-Q05-05` (365-day-old `PERMANENT` `TEST_EVIDENCE` immune to 034 preview & forced cleanup + query by `buildId`) in `qualityos-boot/src/test/java/com/qualityos/boot/artifact/PermanentTestEvidenceTest.java`
- [ ] T021 [P] [US3] Implement `TC-Q05-06` (`S3CompatibleBlobStore` contract test against local mock S3 `HttpServer` verifying `put/get/head/presign/delete`, SHA-256, and fail-fast missing credentials) in `qualityos-storage/src/test/java/com/qualityos/storage/artifact/S3CompatibleBlobStoreTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [ ] T022 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across `TC-Q05-01`..`06`, 018, and 034 regressions
- [ ] T023 Write `specs/070-async-long-run-webhook/acceptance-report.md` and check `[x]` for Q05 in `docs/requirements/qualityos/README.md`

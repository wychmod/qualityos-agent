# Research & Technical Decisions: PRD-Q05 (`070-async-long-run-webhook`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V27** (`V27__async_runs_webhooks_and_evidence.sql`) per `docs/requirements/qualityos/README.md`.

## R-02: Transactional Outbox Without External Message Broker
- **Decision**: Persist `run_webhook_deliveries` on every terminal transition (`COMPLETED`/`FAILED`/`CANCELLED`/`TIMED_OUT`, including startup orphan reconciliation) with a unique constraint on `run_id` guaranteeing **at most 1 delivery record per run**, plus startup catch-up scanning terminal runs with `callback_url IS NOT NULL` missing an outbox row. A virtual-thread poller atomically CAS-claims due rows (`PENDING|RETRYING` -> `DISPATCHING` with lease timestamp) so concurrent ticks never double-POST, opens `ProjectContextHolder.open(new ProjectContext(delivery.projectId(), delivery.env()))`, invokes core SPI `WebhookUrlValidator` (bound to `Sandbox.enforce(HTTP_REQUEST)` in `qualityos-boot`), and dispatches HTTP requests outside DB transactions.
- **Rationale**: Keeps single-JAR zero-middleware deployment intact, preserves ArchUnit `core` isolation (zero `core -> tool` imports), and provides durable exactly-once delivery intent and crash resilience.

## R-03: HMAC-SHA256 Signing Format
- **Decision**: Compute `HMAC_SHA256(secret, timestamp + "." + rawPayloadUtf8)` and send headers:
  - `X-QualityOS-Delivery-Id: <deliveryId>`
  - `X-QualityOS-Timestamp: <epochSeconds>`
  - `X-QualityOS-Signature: v1=<lowercase-hex>`
- **Rationale**: Standard replay-resistant format (identical to Stripe/GitHub webhook patterns) that QA hubs can verify in 5 lines of Java/Python/Node.

## R-04: Pure-JDK SigV4 for `S3CompatibleBlobStore`
- **Decision**: Implement S3 REST operations (`PUT /{bucket}/{key}`, `GET`, `HEAD`, `DELETE`, and query-string presigned `GET` URLs) directly on JDK 21 `java.net.http.HttpClient` with AWS SigV4 signing. When `storage-backend=s3`, `TestEvidenceApiController` computes SHA-256 via `ArtifactBlobStore` and registers the `temporary_artifacts` metadata row via `ArtifactStore.insert` using `"s3:" + bucket + "/" + blobKey` and sentinel `source_run_id = "evidence:" + evidenceId` when `runId` is omitted (satisfying `source_run_id NOT NULL`).
- **Rationale**: Zero external SDK jars, works identically with MinIO, AWS S3, Aliyun OSS S3-compat, and local `com.sun.net.httpserver.HttpServer` contract stubs in `TC-Q05-06`.

## R-05: Existing `RunStatus` & `RunProperties` Compatibility
- **Decision**: Reuse existing `RunStatus.ACCEPTED` for newly accepted async runs and `RunStatus.FAILED` with `terminalReason = "RESTART_INTERRUPTED"` for startup orphan reconciliation (matching `RunRestartIT` and `JpaRunStoreReconcileTest`; reconciling `heartbeat_at IS NULL OR heartbeat_at < cutoff`). Extend existing singular `qualityos.run.*` (`RunProperties`) preserving `default-timeout` and `subscriber-queue-capacity`, and expose new `RunStore` methods as `default` so existing test stubs remain source-compatible.

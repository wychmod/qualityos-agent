# Research & Technical Decisions: PRD-Q05 (`070-async-long-run-webhook`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V27** (`V27__async_runs_webhooks_and_evidence.sql`) per `docs/requirements/qualityos/README.md`.

## R-02: Transactional Outbox Without External Message Broker
- **Decision**: Persist `run_webhook_deliveries` in the same DB transaction (or atomic terminal transition) that marks a `RunRecord` terminal (`COMPLETED`/`FAILED`/`CANCELLED`/`TIMED_OUT`), with a unique constraint on `run_id` guaranteeing **at most 1 delivery record per run**. A scheduled virtual-thread poller picks up `PENDING`/`RETRYING` rows due (`next_retry_at <= now`) and dispatches HTTP requests outside DB transactions.
- **Rationale**: Keeps single-JAR zero-middleware deployment intact while providing durable exactly-once delivery intent and crash resilience.

## R-03: HMAC-SHA256 Signing Format
- **Decision**: Compute `HMAC_SHA256(secret, timestamp + "." + rawPayloadUtf8)` and send headers:
  - `X-QualityOS-Delivery-Id: <deliveryId>`
  - `X-QualityOS-Timestamp: <epochSeconds>`
  - `X-QualityOS-Signature: v1=<lowercase-hex>`
- **Rationale**: Standard replay-resistant format (identical to Stripe/GitHub webhook patterns) that QA hubs can verify in 5 lines of Java/Python/Node.

## R-04: Pure-JDK SigV4 for `S3CompatibleBlobStore`
- **Decision**: Implement S3 REST operations (`PUT /{bucket}/{key}`, `GET`, `HEAD`, `DELETE`, and query-string presigned `GET` URLs) directly on JDK 21 `java.net.http.HttpClient` with AWS SigV4 signing.
- **Rationale**: Zero external SDK jars, works identically with MinIO, AWS S3, Aliyun OSS S3-compat, and local `com.sun.net.httpserver.HttpServer` contract stubs in `TC-Q05-06`.

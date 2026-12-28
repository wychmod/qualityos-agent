# Quickstart Validation Guide: PRD-Q05 (`070-async-long-run-webhook`)

## Verification Commands (Harness H1–H5)

1. **Full Quality & Test Gate (H1, H2, H3)**:
   ```powershell
   mvn -B spotless:apply
   mvn -B clean verify
   ```
   Verify `TC-Q05-01` through `TC-Q05-06`, existing 018 SSE tests, and existing 034 artifact cleanup tests (`TC-034-01..04`) all pass in `TEST-*.xml` with `0` failures.
2. **Secret Redaction Check (H4)**:
   Confirm unit tests assert `qualityos.webhooks.signing-secret` and `qualityos.evidence.s3.secret-key` never appear in logs, `/api/v1/webhooks/deliveries`, or 031 diagnostic reports.
3. **Acceptance Report (H5)**:
   Write `specs/070-async-long-run-webhook/acceptance-report.md` and check `[x]` for Q05 in `docs/requirements/qualityos/README.md`.

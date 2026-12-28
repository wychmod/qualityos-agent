# Quickstart Validation Guide: PRD-Q02 (`067-dual-mode-project-isolation`)

## Prerequisites
- JDK 21, Maven 3.9+, Node.js 20+/24+ (for Vue console rebuild).
- Clean baseline passing `mvn -B clean verify`.

## Verification Commands (Harness H1–H5)

1. **Rebuild Vue 3 Console (H3)**:
   ```powershell
   Push-Location qualityos-web/src/main/frontend
   npm ci
   npm run build
   Pop-Location
   ```
2. **Format + Full Quality & Test Gate (H1, H2, H3)**:
   ```powershell
   mvn -B spotless:apply
   mvn -B clean verify
   ```
   Confirm `TC-Q02-01` through `TC-Q02-06` all execute and pass in `target/surefire-reports/TEST-*.xml` with `0` failures and `0` errors.
3. **CLI Early Validation & JSON Smoke Test (TC-Q02-06)**:
   ```powershell
   # Invalid project rejected immediately (exit != 0)
   java -jar qualityos-boot/target/qualityos-boot-0.2.0.jar run -a smoke -m "hi" --project "../etc" --env fat --output json
   # Valid project/env succeeds (exit == 0, JSON contains projectId="order", env="fat")
   java -jar qualityos-boot/target/qualityos-boot-0.2.0.jar run -a smoke -m "hello" --project order --env fat --output json
   ```
4. **Prod JSON Log Whitelist Check (H1)**:
   Verify automated test asserts `logback-spring.xml` prod encoder includes `projectId` and `env` MDC keys in serialized JSON log lines.
5. **Acceptance Report (H5)**:
   Create `specs/067-dual-mode-project-isolation/acceptance-report.md` recording commit SHA, `TEST-*.xml` total counts, mapping `TC-Q02-01`..`06` to test methods, and check `[x]` for Q02 in `docs/requirements/qualityos/README.md`.

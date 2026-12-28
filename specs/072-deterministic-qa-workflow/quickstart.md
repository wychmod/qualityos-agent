# Quickstart Validation Guide: PRD-Q07 (`072-deterministic-qa-workflow`)

## Verification Commands (Harness H1–H5)

1. **Rebuild Vue Console (H3)**:
   ```powershell
   Push-Location qualityos-web/src/main/frontend
   npm ci
   npm run build
   Pop-Location
   ```
2. **Format + Full Quality, ArchUnit & Test Gate (H1, H2, H3)**:
   ```powershell
   mvn -B spotless:apply
   mvn -B clean verify
   ```
   Verify `TC-Q07-01` through `TC-Q07-06` and `ArchitectureTest` (confirming `core !-> workflow`) pass in `TEST-*.xml` with `0` failures.
3. **Headless CLI Verification (TC-Q07-06)**:
   ```powershell
   java -jar qualityos-boot/target/qualityos-boot-0.2.0.jar workflow run CI-Failure-Triage --vars '{"buildId":"B-1"}' --output json
   ```
4. **Acceptance Report (H5)**:
   Write `specs/072-deterministic-qa-workflow/acceptance-report.md` and check `[x]` for Q07 in `docs/requirements/qualityos/README.md`.

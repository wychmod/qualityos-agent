# Quickstart Validation Guide: PRD-Q06 (`071-container-sandbox-delegation`)

## Verification Commands (Harness H1–H5)

1. **Full Quality & Automated Test Gate (H1, H2, H3)**:
   ```powershell
   mvn -B spotless:apply
   mvn -B clean verify
   ```
   Verify `TC-Q06-01`, `TC-Q06-02`, `TC-Q06-04`, `TC-Q06-05`, `TC-Q06-06` and all 023/025/039 regressions pass in `TEST-*.xml`.
2. **Real Docker Integration Test (TC-Q06-03)**:
   On a machine or CI runner with Docker running:
   ```powershell
   $env:QUALITYOS_TEST_DOCKER_ENABLED = "true"
   mvn -B -pl qualityos-tool -am verify -Dit.test=DockerSandboxBackendIT
   ```
   Confirm `docker ps -a --filter "name=qos-run-"` returns `0` leftover containers.
3. **Acceptance Report (H5)**:
   Write `specs/071-container-sandbox-delegation/acceptance-report.md` (recording whether live Docker IT ran locally or on CI) and check `[x]` for Q06 in `docs/requirements/qualityos/README.md`.

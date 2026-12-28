# Quickstart Validation Guide: PRD-Q04 (`069-multimodal-vision-runtime`)

## Verification Commands (Harness H1–H5)

1. **Rebuild Vue Console (H3)**:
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
   Verify `TC-Q04-01` through `TC-Q04-06` and existing 019/020 tests pass in `TEST-*.xml` with `0` failures and `0` errors.
3. **Zero `v-html` Static Check (H1)**:
   ```powershell
   git grep -n "v-html" qualityos-web/src/main/frontend/src
   ```
   Must return 0 matches.
4. **Acceptance Report (H5)**:
   Write `specs/069-multimodal-vision-runtime/acceptance-report.md` and check `[x]` for Q04 in `docs/requirements/qualityos/README.md`.

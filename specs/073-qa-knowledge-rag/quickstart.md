# Quickstart Validation Guide: PRD-Q08 (`073-qa-knowledge-rag`)

## Verification Commands (Harness H1–H5)

1. **Format + Full Quality, ArchUnit, Tool Classification & Test Gate (H1, H2, H3)**:
   ```powershell
   mvn -B spotless:apply
   mvn -B clean verify
   ```
   Verify:
   - `TC-Q08-01` through `TC-Q08-06` all pass in `TEST-*.xml` with `0` failures.
   - Existing 063 `qualityos-knowledge` tests, `ArchitectureTest`, `ToolAttributesClassificationTest`, and `ToolSandboxWiringTest` all pass.
2. **Acceptance Report (H5)**:
   Write `specs/073-qa-knowledge-rag/acceptance-report.md` and check `[x]` for Q08 in `docs/requirements/qualityos/README.md`.

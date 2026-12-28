# Quickstart Validation Guide: PRD-Q03 (`068-structured-output-contract`)

## Verification Commands (Harness H1–H5)

1. **Full Quality & Automated Test Gate (H1, H2, H3)**:
   ```powershell
   mvn -B spotless:apply
   mvn -B clean verify
   ```
   Verify `TC-Q03-01` through `TC-Q03-06` and existing 018/020/032 tests all pass in `TEST-*.xml` with `0` failures and `0` errors.
2. **Headless Fat JAR CLI Verification (TC-Q03-06)**:
   ```powershell
   # Built-in schema valid JSON output (exit 0, jq/ConvertFrom-Json parses structuredOutput.verdict)
   java -jar qualityos-boot/target/qualityos-boot-0.2.0.jar run -a qa-gate -m "gate check" --schema qa.quality_gate.v1 --output json
   # Unknown schema rejected immediately (exit != 0)
   java -jar qualityos-boot/target/qualityos-boot-0.2.0.jar run -a qa-gate -m "gate check" --schema qa.unknown.v9 --output json
   ```
3. **Acceptance Report (H5)**:
   Write `specs/068-structured-output-contract/acceptance-report.md` and check `[x]` for Q03 in `docs/requirements/qualityos/README.md`.

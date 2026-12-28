# Quickstart Validation Guide: PRD-Q09 (`074-qa-eval-mcp-kit`)

## Verification Commands (Harness H1–H5)

1. **Format + Full Quality, ArchUnit & Test Gate (H1, H2, H3)**:
   ```powershell
   mvn -B spotless:apply
   mvn -B clean verify
   ```
   Verify `TC-Q09-01` through `TC-Q09-06`, existing 059 eval tests, and `ArchitectureTest` (`core !-> eval`) all pass in `TEST-*.xml` with `0` failures.
2. **Headless Fat JAR CLI Verification (H3)**:
   ```powershell
   java -jar qualityos-boot/target/qualityos-boot-0.2.0.jar eval run --dataset ds_sample --target-agent qa-bot --output json
   java -jar qualityos-boot/target/qualityos-boot-0.2.0.jar mcp verify --server sample-qa-mcp --output json
   ```
3. **Final v1.0.0 Sign-off (H5)**:
   Write `specs/074-qa-eval-mcp-kit/acceptance-report.md` and check `[x]` for Q09 in `docs/requirements/qualityos/README.md` (marking Q01–Q09 complete!).

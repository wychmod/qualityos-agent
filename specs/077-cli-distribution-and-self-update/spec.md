# Feature Specification: CLI Zero-Dependency Distribution & Continuous Self-Update (`077-cli-distribution-and-self-update`)

- **PRD**: [Q12-cli-distribution-and-self-update.md](../../docs/requirements/qualityos/Q12-cli-distribution-and-self-update.md)
- **Status**: In Implementation

## User Stories
1. **US1 (Global CLI UX)**: As a QA engineer, after running a single install command, I can run `qos-agent` (or `qos`) directly from any directory without typing `java -jar`.
2. **US2 (Safe Atomic Self-Update & Rollback)**: As a user on Windows/macOS/Linux, I can run `qos-agent upgrade --check`, `qos-agent upgrade`, and `qos-agent upgrade --rollback` with SHA-256 verification and zero Windows file-lock failure.
3. **US3 (Diagnostics & Instant Console Launch)**: As a user, I can run `qos-agent doctor` for instant environment health checks and `qos-agent serve --open` to start and open the Vue console in one command.
4. **US4 (Automated Multi-Channel Release)**: As a maintainer, tagging `v*` triggers `.github/workflows/release.yml` to publish `SHA256SUMS`, cross-platform `jlink` bundles, standalone JAR, and Docker image; `packaging/npm` provides `@qualityos/cli`.

## Non-Negotiable Constraints
- Zero Spring startup overhead for `upgrade` and `doctor`.
- Fail-closed HTTPS + SHA-256 verification; strict version regex preventing path traversal.
- Zero leakage of secret env vars in `doctor` output.
- Zero modification to project `.qualityos/` workspace during CLI upgrade.

# Implementation Plan: `077-cli-distribution-and-self-update`

1. **CLI Core (`qualityos-cli`)**:
   - `com.qualityos.cli.update.CliInstallHome`: resolves `~/.qualityos-cli` (or `$QUALITYOS_HOME`), reads/writes `lib/current.txt`, `install-manifest.json`, `update-state.json`, prunes old versions (keeps latest 3).
   - `com.qualityos.cli.update.SemVer`: parses & compares semantic versions (`0.2.0`, `v0.3.0-nightly.1`), validates safe version tokens.
   - `com.qualityos.cli.update.CliReleaseUpdater`: JDK 21 `HttpClient` querying GitHub Releases API (`latest` / `releases/tags/<v>` / prerelease for `nightly`), enforces HTTPS (localhost exempt for tests), verifies SHA-256 from `SHA256SUMS`, writes immutable `lib/releases/qualityos-boot-<ver>.jar`, atomically updates `lib/current.txt` + `install-manifest.json`, supports `--rollback`.
   - `com.qualityos.cli.command.UpgradeCommand`, `DoctorCommand`, enhanced `ServeCommand` (`--port`, `--host`, `--open`), wired in `QualityOsCli`.
2. **Distribution & Packaging**:
   - `scripts/install.ps1`, `scripts/install.sh` (remote GitHub Releases installer + SHA-256 check + PATH setup).
   - `scripts/install-local.ps1`, `scripts/install-local.sh` (local source build installer into `~/.qualityos-cli`).
   - `packaging/npm/` (`@qualityos/cli` thin wrapper + `postinstall.mjs` + Node unit tests).
   - `Dockerfile` + `.github/workflows/release.yml` (cross-platform `jlink` bundles + JAR + `SHA256SUMS` + GHCR image).
3. **Verification**:
   - `CliReleaseUpdaterTest` + `DoctorAndUpgradeCommandTest` in `qualityos-cli`.
   - `node --test packaging/npm/test/*.test.mjs`.
   - Full `mvn -B spotless:apply && mvn -B verify` + `verify.py`.
   - Real local install via `scripts/install-local.ps1` and live check of `qos-agent --version` / `qos doctor`.

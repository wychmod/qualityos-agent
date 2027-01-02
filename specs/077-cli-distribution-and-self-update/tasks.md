# Tasks: `077-cli-distribution-and-self-update`

- [x] T001 Author PRD-Q12 and Spec-Kit 077 docs
- [x] T002 Implement `SemVer`, `CliInstallHome`, and `CliReleaseUpdater` in `qualityos-cli`
- [x] T003 Implement `UpgradeCommand`, `DoctorCommand`, `ServeCommand` (`--port`/`--host`/`--open`), and register in `QualityOsCli`
- [x] T004 Write JUnit 5 tests (`CliReleaseUpdaterTest`, `DoctorAndUpgradeCommandTest`)
- [x] T005 Create `scripts/install.ps1`, `scripts/install.sh`, `scripts/install-local.ps1`, `scripts/install-local.cmd`, `scripts/install-local.sh`
- [x] T006 Create `packaging/npm/` (`@qualityos/cli` thin launcher + tests), `Dockerfile`, and `.github/workflows/release.yml`
- [x] T007 Run Node tests, full Maven verify, and `verify.py`
- [x] T008 Install `qos-agent` globally on local machine via `scripts/install-local.cmd -Rebuild` and verify live
- [x] T009 Write `acceptance-report.md`, check off Q12 in `README.md`, commit, and push to `main`

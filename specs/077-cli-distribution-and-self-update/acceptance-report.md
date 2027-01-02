# 验收报告：`077-cli-distribution-and-self-update`（PRD-Q12 CLI 零依赖分发与持续自更新）

- **Feature**：`077-cli-distribution-and-self-update` / `PRD-Q12`
- **日期**：2027-01-02
- **分支**：`main`
- **验收结论**：**PASS（H1–H5 全门禁与本机实装验证通过）**

---

## 1. 交付范围总结

### 1.1 CLI 自更新与诊断内核（`qualityos-cli`，零 Spring 秒回）
- [SemVer.java](../../qualityos-cli/src/main/java/com/qualityos/cli/update/SemVer.java)：零回溯语义版本解析与安全版本 Token 校验（拒绝路径穿越）。
- [CliInstallHome.java](../../qualityos-cli/src/main/java/com/qualityos/cli/update/CliInstallHome.java)：托管安装目录 `~/.qualityos-cli`（支持 `QUALITYOS_HOME`），通过不可变版本包 `lib/releases/qualityos-boot-<ver>.jar` + 原子指针 `lib/current.txt` 实现 Windows/macOS/Linux 无锁升级与最近 3 版本保留回滚。
- [CliReleaseUpdater.java](../../qualityos-cli/src/main/java/com/qualityos/cli/update/CliReleaseUpdater.java)：JDK 21 `HttpClient` 对接 GitHub Releases API（`stable`/`nightly`/指定版本），强制 HTTPS（回环测试地址除外）、强制校验 `SHA256SUMS`（Fail-Closed）、写入 `install-manifest.json` 与非阻塞 `update-state.json`。
- [UpgradeCommand.java](../../qualityos-cli/src/main/java/com/qualityos/cli/command/UpgradeCommand.java)（`qos-agent upgrade`）、[DoctorCommand.java](../../qualityos-cli/src/main/java/com/qualityos/cli/command/DoctorCommand.java)（`qos-agent doctor`，脱敏体检）、[ServeCommand.java](../../qualityos-cli/src/main/java/com/qualityos/cli/command/ServeCommand.java)（新增 `--port` / `--host` / `--open`）及 [QualityOsCli.java](../../qualityos-cli/src/main/java/com/qualityos/cli/QualityOsCli.java)（`stderr` 静默缓存更新提示）。

### 1.2 多渠道分发脚本、薄 npm 壳包与自动发版流水线
- 远端一键安装：[scripts/install.ps1](../../scripts/install.ps1)（Windows，支持零依赖 `jlink` JRE 包 + SHA-256 校验 + PATH 注册）、[scripts/install.sh](../../scripts/install.sh)（macOS/Linux）。
- 本地源码热装：[scripts/install-local.ps1](../../scripts/install-local.ps1)、[scripts/install-local.cmd](../../scripts/install-local.cmd)、[scripts/install-local.sh](../../scripts/install-local.sh)。
- Codex 同款薄 npm 壳包：[packaging/npm/](../../packaging/npm/package.json)（`@qualityos/cli`，提供 `qos-agent` / `qos` 双命令与 SHA-256 `postinstall` 下载器及 Node 单测）。
- 持续发版与容器镜像：[`.github/workflows/release.yml`](../../.github/workflows/release.yml)（打 `v*` 标签或手动触发 `stable`/`nightly`，全量校验后产出跨平台 `jlink` 零依赖包、`SHA256SUMS`、GitHub Release 及 GHCR 镜像）与根目录 [`Dockerfile`](../../Dockerfile)。

---

## 2. Harness 验证结果

| 门禁层 | 验证命令 / 载体 | 实跑结果 |
| --- | --- | --- |
| **H1 · 静态与安全门禁** | `mvn -B verify`（Spotless + Checkstyle + 阿里 P3C PMD 6.55 + SpotBugs + Find Security Bugs） | **PASS**（0 违规、0 BugInstance） |
| **H2 · Java 自动化测试** | XML 统计口径 `qualityos-*/target/{surefire,failsafe}-reports/TEST-*.xml` | **PASS**：Surefire **2,740** + Failsafe **15** = **2,755**（0 Failures, 0 Errors, 4 Skipped；较 Q10/Q11 净增 5 项 CLI 自更新与诊断用例） |
| **H2 · npm 壳包测试** | `cd packaging/npm && npm test` | **PASS**：**3 / 3** |
| **H4 · Fat JAR 冒烟** | `py -3 examples/quickstart/verify.py qualityos-boot/target/qualityos-boot-0.2.0.jar` | **PASS**（`OpenAPI paths=108`） |
| **H5 · 本机实装实测** | `scripts\install-local.cmd -Rebuild` + `qos-agent --version` + `qos doctor --output json` + `qos upgrade --help` + `qos serve --help` | **PASS**（已注册 `%USERPROFILE%\.qualityos-cli\bin` 至用户 PATH） |

---

## 3. 验收用例矩阵（`TC-Q12-*`）

| 用例编号 | 覆盖能力 | 验证载体 | 结果 |
| --- | --- | --- | --- |
| `TC-Q12-01` | SemVer 比较、安全版本正则（拒路径穿越）与 HTTPS 强校验 | `CliReleaseUpdaterTest` | PASS |
| `TC-Q12-02` | 完整自更新下载、`SHA256SUMS` 校验、原子切换 `current.txt` 与 `--rollback` | `CliReleaseUpdaterTest` | PASS |
| `TC-Q12-03` | SHA-256 篡改 Fail-Closed 拦截且不破坏原激活指针 | `CliReleaseUpdaterTest` | PASS |
| `TC-Q12-04` | `doctor --output json` 脱敏诊断与 `upgrade --rollback` 命令入口 | `DoctorAndUpgradeCommandTest` | PASS |
| `TC-Q12-05` | `@qualityos/cli` 指针解析、路径穿越拒绝、JRE 优先级与 SHA-256 校验 | `packaging/npm/test/launcher.test.mjs` | PASS |
| `TC-Q12-06` | 本机执行 `install-local.cmd` 后直接调用 `qos-agent` / `qos` 全命令通过 | 实机命令行验收 | PASS |

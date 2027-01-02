# PRD-Q12：CLI 零依赖分发、全局命令安装与持续自更新体系（`qos-agent`）

> **一句话总结（本 PRD 是干什么的）**：将 QualityOS 从开发者构建产物（`java -jar qualityos-boot-0.2.0.jar`）升级为与 Codex / Claude Code 一致的标准本地 CLI 产品：用户通过一键脚本或 `npm i -g @qualityos/cli` 安装后，直接在任意目录运行 `qos-agent`（短别名 `qos`），提供零 Spring 秒回的 `qos-agent upgrade`（SHA-256 校验 + Windows 无锁原子切换 + 一键回滚）、`qos-agent doctor` 环境体检、`qos-agent serve --open` 一键拉起新版控制台，以及基于 GitHub Releases（含 `jlink` 精简 JRE 与 Docker 镜像）的持续自动发版流水线。

---

## 1. 背景与痛点

1. 当前 `qualityos-boot` 产出可执行 Fat JAR，虽然内部主类已是标准 Picocli 命令行（`qos-agent`），但用户仍需手动敲 `java -jar qualityos-boot-0.2.0.jar ...`，体验割裂且不符合现代 AI CLI 心智。
2. 缺乏统一的安装目录约定与自动更新能力，每次升级都需要重新拷贝 JAR，且在 Windows 上直接覆盖正在运行的 JAR 会触发文件锁失败。
3. 缺少标准发版工作流（GitHub Releases + SHA-256 校验和 + 平台安装包 + npm 壳包 + Docker 镜像）。

---

## 2. 功能需求

### FR-Q12-01：托管安装目录与无锁原子切换机制（Windows / macOS / Linux 通用）
- 安装根目录默认为 `$QUALITYOS_HOME` 或 `~/.qualityos-cli/`（与各项目目录 `.qualityos/` 彻底解耦，升级绝不触碰任何项目 SQLite 库、Agent 或记忆）：
  - `bin/`：`qos-agent.cmd`、`qos.cmd`（Windows）与 `qos-agent`、`qos`（macOS / Linux）全局启动器
  - `lib/releases/qualityos-boot-<version>.jar`：按版本隔离存放的不可变发行包
  - `lib/current.txt`：单行文本指针（如 `releases/qualityos-boot-0.2.0.jar`），通过临时文件 + 原子移动切换
  - `runtime/`：可选的 `jlink` 精简 JRE（Release 平台包内置，宿主机零 JDK 依赖；若无则自动回退系统 Java 21）
  - `install-manifest.json` & `update-state.json`：记录当前版本、更新通道（`stable` / `nightly`）、SHA-256 与非阻塞更新检查缓存
- 启动器读取 `lib/current.txt` 解析目标 JAR；升级时下载新版本到独立文件并原子更新指针，从而在 **Windows 运行自身 `qos-agent upgrade` 时零文件锁冲突**，并保留最近 3 个历史版本支持秒级回滚。

### FR-Q12-02：`qos-agent upgrade` 自更新子命令
- 支持参数：`--check`、`--channel stable|nightly`、`--to <v>`（别名 `--target-version`）、`--repo <owner/repo>`、`--api-base <url>`、`--home <dir>`、`--rollback`、`--force`、`--output text|json`。
- **安全与完整性（Fail-Closed）**：
  - 仅允许 `https://` 远端地址（仅在显式指向 `127.0.0.1` / `localhost` 时放行 `http://` 供本地测试或内网回环代理）；
  - 版本标识严格校验 `^[a-zA-Z0-9._-]+$`，禁止路径穿越；
  - 下载新 JAR 后强制比对同 Release 的 `SHA256SUMS`，任一字节不匹配立即删除临时文件并非零退出；
  - 失败时 `lib/current.txt` 原样不动，保证现有 CLI 永不损坏。

### FR-Q12-03：`qos-agent doctor` 环境体检与 `qos-agent serve --open`
- `qos-agent doctor`（零 Spring 秒回，支持 `--output text|json`）：检测 CLI 版本、安装模式、Java 运行时版本（需 ≥ 21）、工作区 `.qualityos/` 状态、脱敏大模型环境变量检测（绝不回显明文 Key）、以及缓存更新状态。
- `qos-agent serve` 新增 `--port`、`--host` 与 `--open` 参数：启动 Web 控制台后可选自动打开默认浏览器访问 `/admin/`。
- 非阻塞更新提示：当 `update-state.json` 存在新版本且未设置 `QUALITYOS_NO_UPDATE_CHECK=1` 时，仅向 `stderr` 输出一行提示，绝不污染 `stdout` 或 `--output json`。

### FR-Q12-04：多渠道分发包与持续发版流水线
- **一键安装脚本**：`scripts/install.ps1`（Windows PowerShell）与 `scripts/install.sh`（macOS / Linux），校验 SHA-256 并写入 PATH。
- **本地开发热装脚本**：`scripts/install-local.ps1` 与 `scripts/install-local.sh`，一键将当前源码构建产物安装/刷新到本机全局 `qos-agent` / `qos`。
- **Codex 同款薄 npm 壳包**：`packaging/npm/`（`@qualityos/cli`），注册 `qos-agent` 与 `qos` 双命令，通过 `postinstall` 从 GitHub Releases 下载并校验运行包。
- **GitHub Releases 自动发版 + Docker 镜像**：`.github/workflows/release.yml`（打 `v*` 标签或手动触发 `stable`/`nightly`）自动跑全量验证、产出跨平台 `jlink` 零依赖包、`SHA256SUMS`、GitHub Release 及 `ghcr.io` 容器镜像（配套根目录 `Dockerfile`）。

---

## 3. Harness 验收用例（`TC-Q12-*`）

| 用例编号 | 验收场景 | 自动化验证载体 |
| --- | --- | --- |
| `TC-Q12-01` | SemVer 比较与通道选择（`0.2.0 < 0.2.1 < 0.3.0`，忽略 `v` 前缀，拒绝路径穿越版本号） | `CliReleaseUpdaterTest` |
| `TC-Q12-02` | `qos-agent upgrade --check` 与完整升级流程（本地 Mock GitHub API + JAR + `SHA256SUMS` 验证，原子切换 `lib/current.txt` 并保留历史版本供 `--rollback`） | `CliReleaseUpdaterTest` |
| `TC-Q12-03` | SHA-256 校验失败与非 HTTPS 恶意下载地址被 Fail-Closed 拦截，现有 `current.txt` 零破坏 | `CliReleaseUpdaterTest` |
| `TC-Q12-04` | `qos-agent doctor --output json` 输出完整诊断字段且严格脱敏 API Key | `DoctorAndUpgradeCommandTest` |
| `TC-Q12-05` | `packaging/npm` 薄壳包解析 `current.txt`、校验 SHA-256 与环境变量优先级 | `packaging/npm/test/launcher.test.mjs` |
| `TC-Q12-06` | 本机执行 `scripts/install-local.ps1` 后，新开进程直接执行 `qos-agent --version`、`qos --version`、`qos-agent doctor` 全绿 | 实机命令行验收 + 验收报告留证 |

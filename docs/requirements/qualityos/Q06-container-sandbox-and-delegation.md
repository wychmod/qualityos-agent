# PRD-Q06：容器级执行沙箱与跨 Agent 受控委派升级

> **本 PRD 是干什么的**：补齐 AI 编写并运行测试代码时最关键的两块生产能力——① 为 `ShellTools`（已含 039 结构化输出、截断与截止时间）引入**容器级执行沙箱（Docker / K8s Ephemeral Pod）**，把 AI 生成的单测/接口脚本/Playwright 命令彻底关进无网或受限网络的隔离容器中运行，保护宿主机；② 放开并强化 023 的**跨 Agent 受控委派（支持跨角色与异步工单）**，让 `Planner`、`Generator`、`Healer` 等专职测试 Agent 能在共享预算、权限交集和 Git Worktree 隔离下安全协作。

---

## 1. 背景与目标

- **测开安全痛点**：只靠应用层 `WhitelistSandbox` 在宿主机直接跑 `mvn test` / `pytest` / `npx playwright test` 仍有隐患——AI 写的测试脚本可能误删宿主机临时目录、耗尽宿主机内存/CPU、或偷偷访问未授权内网。测开生产环境必须支持**一键切换容器隔离执行**。
- **多角色协作痛点**：023 早期出于保守把跨 Agent 委派和异步工单默认锁死，仅支持“同 Agent 单层只读同步”。而测开典型闭环需要主控 Agent 将“代码分析（只读）”、“测试代码编写（Worktree 写）”、“日志归因（只读）”分派给不同专业 Profile 的子 Agent。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **命令执行后端 SPI 与容器沙箱实现（`qualityos-tool`）**：
   - 在 `ShellTools` 底层抽象 `CommandExecutionBackend` SPI（严格保持 039 的 `ShellTools.CommandResult(exitCode, stdout, stderr, terminationStatus, stdoutTruncated, stderrTruncated)` 6 字段契约与 `ToolSandboxWiringTest` 首行 `sandbox.enforce` 不变）。
   - 保留 `LocalProcessBackend`（开发/轻量单机模式，受 `WhitelistSandbox` 约束）。
   - 新增 `DockerSandboxBackend`（并预留 `KubernetesPodBackend` 接口与配置模型）：
     - **资源硬上限**：强制配置 `--cpus`、`--memory`、`--pids-limit`、`--read-only`（只读根文件系统 + 受限 `/tmp` tmpfs）、非 root 用户（`--user`）、`--cap-drop=ALL`、`--security-opt=no-new-privileges`；
     - **网络隔离策略**：默认 `--network=none`（纯单测/编译离线跑）；需连测试环境时仅允许按 `(projectId, env)` 显式绑定的隔离容器网络；
     - **工作区挂载**：仅把当前 025 活动的 `TaskWorkspace`（或只读代码卷）挂载进容器 `/workspace`，严禁挂载宿主机根目录或 Docker Socket；
     - **超时强杀与必清容器**：到达 039 统一截止时间或运行取消时，强制 `docker kill` + `docker rm -f`，绝不留僵尸容器；
     - **镜像白名单**：仅允许配置里明确登记的受信任镜像前缀（如 `registry.internal/qa-runner:*`），拒绝 Agent 自行指定镜像。
2. **跨 Agent 与异步受控委派升级（`qualityos-core/delegation` + Flyway V28）**：
   - 在 `AGENT.md` frontmatter 与 `Profile.DelegationConfig` 中兼容既有 `allowed_targets` 并支持简写 `allowed_delegates: [qa-planner, qa-generator, qa-healer]`（白名单为空 = 禁止跨 Agent 委派，默认 fail-closed）。
   - 支持**有界深度与防环检测**：`maxDepth` 可配置（默认 1，最高允许 2，强制记录 `delegation_chain` 路径，出现跨 Agent 环 `A -> B -> A` 立即以既有 `DelegationRejectionReason.CYCLE_DETECTED` 拒绝，超深度以 `DEPTH_LIMIT_EXCEEDED` 拒绝，同时保持 023 同 Agent 单层委派 `A -> A` 兼容）。
   - 放开受控异步工单与并行写入门禁：
     - 委派权限恒取 **调用方运行时 Grant ∩ 委派白名单 ∩ 目标 Agent 声明 ∩ 请求工具 ∩ 目录可用性** 交集（子 Agent 绝不能帮父 Agent 提权）；
     - 任何携带写工具的子工单仍强制要求绑定独立 025 `TaskWorkspace`（支持 `DIRECTORY` 与 `GIT_WORKTREE`；拿不到即 `WRITE_REQUIRES_TASK_WORKSPACE` 拒绝）；
     - 共享父运行总预算（总超时、总 Token 预算、最大子工单数）；父运行取消时级联取消全部在途子工单；
     - 保持 023 审计对账：子运行携带 `parent_run_id`、`work_order_id` 和相同 `trace_id`（Flyway V28 复用 V12 已有 `target_profile_name` 与 `idx_work_orders_parent_run`，仅补充 `delegation_chain_json`、`execution_backend` 与 `idx_work_orders_target_profile`）。

### 2.2 本期明确不做（Out of Scope）

- 不自建容器调度集群（K8s 集群本身由运维/基础设施提供）。
- 不做开放式“任意自由对话多 Agent 群聊”（确定性多步流水线编排由 Q07 `qualityos-workflow` 负责）。

---

## 3. 功能需求（FR）

- **FR-Q06-01（039 契约 100% 透传）**：无论底层走本地进程还是 Docker 容器，非零退出码均完整保留有界头尾 `stdout` + `stderr`、截断标记与统一超时语义。
- **FR-Q06-02（容器逃逸与资源耗尽防护）**：容器内脚本无法写根文件系统、无法访问未授权网络、无法 fork 炸弹拖垮宿主机、超时后容器被 100% 清理。
- **FR-Q06-03（未配置镜像/未就绪 fail-closed）**：启用了 `container` 沙箱模式但 Docker daemon 不可用或镜像不在白名单时，直接明确失败（`SANDBOX_BACKEND_UNAVAILABLE` / `IMAGE_NOT_ALLOWED`），**绝不静默降级回宿主机直跑**！
- **FR-Q06-04（跨 Agent 委派零提权、零死循环）**：父 Agent 无权访问的工具即使目标子 Agent 声明了该工具，在委派执行期也被三方交集裁掉；形成调用环时直接拒单。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态、架构与安全检查

- [ ] `mvn -B clean verify` 全绿；Docker 命令组装全程使用 `ProcessBuilder` 参数数组（严禁经 `sh -c` 字符串拼接导致命令注入），并通过 SpotBugs/FindSecBugs 检查。

### H2 · 自动化验收用例矩阵（TC-Q06-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q06-01** | 容器命令组装与安全参数契约（单测必跑） | 验证 `DockerSandboxBackend` 构造的 argv 必含 `--rm`、`--read-only`、`--cap-drop=ALL`、`--security-opt=no-new-privileges`、`--pids-limit`、`--memory`、`--cpus`、`--network=none`（离线档）；白名单外镜像直接拒答；`workDir` 越出活动 `TaskWorkspace` 直接拒答 |
| **TC-Q06-02** | 容器不可用时严格 fail-closed | 启用 `backend=docker` 且指向无效 daemon：执行 `shell` 直接抛 `SANDBOX_BACKEND_UNAVAILABLE`，断言 `LocalProcessBackend` 调用次数 = 0（绝不静默降级宿主机） |
| **TC-Q06-03** | 真实 Docker 隔离与超时强杀（Docker IT） | 当环境存在可用 Docker（`@EnabledIfEnvironmentVariable` 或 Docker 可达探测，无 Docker 须在验收报告登记）：容器内跑非零退出并输出大 stdout → 完整拿回退出码与截断头尾；容器内跑 `sleep 60` 配 2s 超时 → 2s 内返回 `terminationStatus="TIMED_OUT"` 且 `docker ps -a` 无残留容器 |
| **TC-Q06-04** | 跨 Agent 委派三方权限交集与零提权 | 父 Agent `qa-orchestrator`（仅持读工具）委派给 `qa-generator`（声明了读 + 写文件工具）且未授予写权：`qa-generator` 尝试调用 `write_file` 返回 `DENIED`；授权写权但无活动 `TaskWorkspace` 时返回 `WRITE_REQUIRES_TASK_WORKSPACE`；绑定独立 Git Worktree 后写入成功且不污染主工作区 |
| **TC-Q06-05** | 跨 Agent 判环与深度封顶 | 配置 `A -> B -> A` 委派链：执行到回环处立即返回 `CYCLE_DETECTED`（零子模型调用）；超过 `maxDepth` 立即拒绝 `DEPTH_LIMIT_EXCEEDED` |
| **TC-Q06-06** | 异步跨 Agent 工单父子取消级联与审计对账 | 父运行派发 2 张异步跨 Agent 子工单后立即取消父运行：两张子工单在有界时间内全部转为 `CANCELLED`，且通过 `GET /api/v1/audit/traces/{traceId}` 可完整关联父运行与全部子运行的 `llm_calls` / `tool_invocations` |

### H3 · 双轨迁移与回归验证

- [ ] SQLite 与 PostgreSQL 双轨 `V28__delegation_cross_agent_and_sandbox.sql` 均通过迁移与回归测试。
- [ ] 回归既有 023、025、039 全部测试用例 100% 通过。

### H4 · 全局红线核对

- [ ] 容器输出排空严格遵循 039 有界头尾缓冲，容器吐出 100MB 日志不导致宿主机 JVM OOM。
- [ ] 容器管理命令全程不在 `synchronized` 锁内阻塞。

### H5 · 完成签收

- [ ] TC-Q06-01 ~ 06 落地自动化测试且全绿（含真实 Docker 环境实跑记录），输出 `acceptance-report.md` 并更新总索引。

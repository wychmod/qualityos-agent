# 验收报告：PRD-Q06 容器执行沙箱与受控跨 Agent 委派（`071-container-sandbox-delegation`）

- **验收日期**：2026-12-30
- **对应 PRD**：`docs/requirements/qualityos/Q06-container-sandbox-and-delegation.md`
- **验收状态**：✅ 全量 `mvn -B clean verify` 全绿（Spotless / Checkstyle / 阿里 P3C / SpotBugs+FindSecBugs / ArchUnit 随反应器通过）
- **Flyway 迁移**：**V28**（`delegation_cross_agent_and_sandbox`，SQLite / PostgreSQL 双轨）
- **分支**：`wychmod/feat-071-container-sandbox`（从 `origin/main` 的 `8200056f` 拉出）
- **基线**：`origin/main` `8200056f`（Q05）为 **Surefire 2,591 + Failsafe 15 = 2,606**，skipped 3；本 Feature 净增 **14** 项，门禁落地后 **Surefire 2,605 + Failsafe 15 = 2,620**，skipped 4

> 计数口径：仓库根 `mvn -B clean verify` 于 **2026-12-30T02:07:11+08:00** 结束，`BUILD SUCCESS`，总耗时 05:18。测试数从 `qualityos-*/target/{surefire,failsafe}-reports/TEST-*.xml` 的 `tests` / `failures` / `errors` / `skipped` 属性汇总（379 个 XML，属性各自匹配，不依赖属性顺序）。

---

## 1. 门禁实跑结果

### 1.1 测试

命令（仓库根目录）：

```text
mvn -B clean verify
```

| 模块 | 报告 | tests | failures | errors | skipped |
| --- | --- | ---: | ---: | ---: | ---: |
| qualityos-core | surefire | 1026 | 0 | 0 | 0 |
| qualityos-tool | surefire | 425 | 0 | 0 | 1 |
| qualityos-web | surefire | 313 | 0 | 0 | 0 |
| qualityos-storage | surefire | 235 | 0 | 0 | 0 |
| qualityos-boot | surefire | 162 | 0 | 0 | 2 |
| qualityos-cli | surefire | 116 | 0 | 0 | 0 |
| qualityos-persona | surefire | 98 | 0 | 0 | 0 |
| qualityos-memory | surefire | 73 | 0 | 0 | 0 |
| qualityos-provider | surefire | 72 | 0 | 0 | 0 |
| qualityos-channel-cli | surefire | 57 | 0 | 0 | 0 |
| qualityos-knowledge | surefire | 28 | 0 | 0 | 0 |
| **Surefire 合计** | | **2,605** | **0** | **0** | **3** |
| qualityos-boot | failsafe | 15 | 0 | 0 | 1 |
| **Failsafe 合计** | | **15** | **0** | **0** | **1** |
| **总计** | | **2,620** | **0** | **0** | **4** |

相对 Q05 的模块差：storage **232 → 235**（+3，`MigrationV28DelegationSandboxTest`）、tool **421 → 425**（+3 `DockerSandboxBackendTest` + 1 `DockerSandboxBackendIT`）、boot surefire **155 → 162**（+6 `CrossAgentDelegationSecurityTest` + 1 `AsyncCrossAgentCancellationAuditTest`）。其余模块与 Q05 相同。

Skipped 4 的构成：

- boot surefire 2 + failsafe 1：与 Q05 相同的 3 条 PostgreSQL `assumeTrue`（本地无 PG 实库）。
- tool surefire 1：`DockerSandboxBackendIT` 整类跳过。日志原文：`Tests run: 1, Failures: 0, Errors: 0, Skipped: 1`。本机没有可用的 Docker 守护进程 / 镜像，`@EnabledIf("dockerReady")` 在进测试体之前返回 false。
- `CrossAgentDelegationSecurityTest` 日志为 `Tests run: 6, Failures: 0, Errors: 0, Skipped: 0`。含 Git worktree 的 `writeStaysInsideGitWorktree` **实际执行**，不是跳过。

### 1.2 静态与架构门禁

同一轮 `mvn -B clean verify` 内：

| 关卡 | 结果 |
| --- | --- |
| Spotless / Checkstyle / 阿里 P3C（PMD 6.55） | 反应器 12 个模块全部 SUCCESS。复杂度与魔法值按命名常量和方法拆分修正，未加 PMD 抑制 |
| SpotBugs（effort Max / threshold Low）+ Find Security Bugs | 各模块 `BugInstance size is 0` |
| ArchUnit | `com.qualityos.arch.ArchitectureTest` **4/4**，0 失败 |
| OWASP dependency-check | 本地默认跳过（`Skipping dependency-check`），与既有门禁口径一致 |

**本 Feature 新增的 SpotBugs 定点抑制**（均带 `justification` 与撤销条件）：

| 位置 | 规则 | 理由 |
| --- | --- | --- |
| `ContainerSandboxProperties` | `EI_EXPOSE_REP` / `EI_EXPOSE_REP2` | Spring 绑定要写入可变 `Map` / `List`。撤销条件：绑定后立刻折成不可变副本并改用构造器绑定 |
| `DockerSandboxBackend` 构造器 | `EI_EXPOSE_REP2` | 注入的配置单例，本类不返回它。撤销条件：新增返回该字段的 getter |
| `DockerSandboxBackend.containerName` | `PREDICTABLE_RANDOM` | 容器名只防同机重名，不是凭证；`SecureRandom` 会在 `synchronized` 里做阻塞 IO，钉住虚拟线程。撤销条件：把容器名当作不可猜测的安全边界 |

`ShellTools.closeLaunched` 的清理失败改为记 `LOG.debug` 并恢复中断，**没有**用 `DE_MIGHT_IGNORE` 抑制。`AuditQueryApiController` 把 `ObjectProvider<WorkOrderStore>.getIfAvailable()` 留在 `visibleWorkOrders`，构造器只保存 provider，避免 `CT_CONSTRUCTOR_THROW`。`COMMAND_INJECTION` 仍只在既有的 `ShellTools.shell` 上；`DockerSandboxBackend` 只调用注入的 `ShellProcessLauncher`，不自己 `new ProcessBuilder`。

---

## 2. Harness 用例落点（TC-Q06-01 ~ TC-Q06-06）

| 用例 | 验证目标 | 自动化测试落点 | 本轮结果 |
| --- | --- | --- | --- |
| **TC-Q06-01** | 硬化 argv、镜像白名单、前导 `-`、空工作区与越界路径拒绝 | `com.qualityos.tool.builtin.DockerSandboxBackendTest#hardenedArgvAndDenials`、`#envNetworkIsValidated` | ✅ PASS（3 项中的前 2 项；日志 `Tests run: 3`） |
| **TC-Q06-02** | 守护进程不可用 → `SANDBOX_BACKEND_UNAVAILABLE`，`LocalProcessBackend` 调用次数为 0 | `DockerSandboxBackendTest#unavailableDaemonDoesNotFallBack` | ✅ PASS |
| **TC-Q06-03** | 真实 Docker：大 stdout 头尾截断 + `sleep` 在 2s 超时内 `TIMED_OUT`，且 `docker ps -a` 无残留容器 | `com.qualityos.tool.builtin.DockerSandboxBackendIT#largeStdoutTruncatedAndTimeoutLeavesNoContainer` | ⏭ SKIPPED（无 Docker 守护进程；见 §7） |
| **TC-Q06-04** | 只读父运行丢掉写工具；无 Git 源拒绝；写入只落在 Git worktree | `com.qualityos.boot.delegation.CrossAgentDelegationSecurityTest#readOnlyParentDropsWriteTool`、`#writeWithoutGitSourceRejected`、`#writeStaysInsideGitWorktree` | ✅ PASS（该类 6/6，0 skipped） |
| **TC-Q06-05** | `A→B→A` 为 `CYCLE_DETECTED`；超深度 `DEPTH_LIMIT_EXCEEDED` 且子运行 0 次；同 Agent `A→A` 不是环 | `#crossAgentCycleDetected`、`#depthLimitRejectsBeforeChildRuns`、`#sameAgentLoopIsNotACycle` | ✅ PASS |
| **TC-Q06-06** | 父运行取消后两张异步跨 Agent 工单都是 `CANCELLED`，同一 `traceId` 审计能对上链路 | `com.qualityos.boot.delegation.AsyncCrossAgentCancellationAuditTest#parentCancelCascadesAndAuditShowsChain` | ✅ PASS（`Tests run: 1`） |

023 / 025 / 039 回归随全量门禁一起跑过：`DefaultDelegationServiceTest` 21、`DelegationPolicyTest` 12、`DelegationToolsTest` 9、`ShellToolsTest` 17、`TaskWorkspaceServiceTest` 12，均为 0 失败。`ToolSandboxWiringTest` 仍要求 `shell` 的首条字节码是 `sandbox.enforce`；`delegateTask` 的豁免键已改到 8 参签名。

### 逐条断言要点

- **TC-Q06-01**：镜像不在白名单或不符合 `^[a-zA-Z0-9][a-zA-Z0-9._:/@-]{0,255}$` 时抛 `IMAGE_NOT_ALLOWED`，且不调用启动器。工作区为 null，或规范化后等于 / 位于 `/`、`/var/run/docker.sock`、`/etc`、`/proc`、`/sys` 之下，直接拒绝。Windows 上 `Path.of("/etc")` 会带盘符，规范化先去掉 `X:` 再按 `/` 比较。合法环境网络写入 `--network=<name>`；非法网络在健康检查之前失败关闭。
- **TC-Q06-02**：`docker version` 失败映射为 `SANDBOX_BACKEND_UNAVAILABLE`。`backend=docker` 时不会改走 `LocalProcessBackend`。
- **TC-Q06-04**：调用方工具集取父授权的直调工具（无授权时取 `allDeclaredTools()`）。写工具不在只读父运行的交集里。跨 Agent 且含写工具时分配 `GIT_WORKTREE`；没有允许的源仓库则 `WRITE_REQUIRES_TASK_WORKSPACE`，不静默退回普通目录。本机有 git 时，写入落在 worktree，主工作区不变。
- **TC-Q06-05**：回环只在「目标不是父画像、且已在链上」时成立，所以同 Agent 的 `A→A` 仍可走 023 的深度 1。有效深度是 `min(yaml max-depth, profile max_depth)`，再夹到 `0..2`。画像写 `max_depth: 2` 也不能超过全局上限 1。超限在子运行启动前拒绝。
- **TC-Q06-06**：`ASYNC` 在 `pauseForChild` 之前返回 `RUNNING`。许可与级联清理交给子虚拟线程的 `finally`。父取消后两张工单收敛为 `CANCELLED`。`GET /api/v1/audit/traces/{traceId}` 的 `workOrders` 带 `delegationChain` 与 `executionBackend`，并按父会话做对象级可见性过滤。

---

## 3. V28 双轨迁移

| 轨道 | 文件 | 验证 |
| --- | --- | --- |
| SQLite | `db/migration/sqlite/V28__delegation_cross_agent_and_sandbox.sql` | `MigrationV28DelegationSandboxTest#sqliteAddsChainBackendAndTargetIndex`、`#chainAndBackendRoundTrip`：真 SQLite 跑到 V28 后 `work_orders` 有 `delegation_chain_json`（默认 `[]`）与 `execution_backend`（默认 `local`），索引 `idx_work_orders_target_profile` 在 `(target_profile_name, created_at DESC)`。不新增 `target_agent`，不重复 V12 的 `idx_work_orders_parent_run` |
| PostgreSQL | `db/migration/postgresql/V28__delegation_cross_agent_and_sandbox.sql` | `#postgresqlScriptMatchesContract`：`ADD COLUMN IF NOT EXISTS`，`execution_backend VARCHAR(32) NOT NULL DEFAULT 'local'`。本迁移没有新的 `Instant` 列，因此没有 `TIMESTAMPTZ`，也没有把时间写成 `BIGINT` |

`MigrationV28DelegationSandboxTest` 在全量日志中为 `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`。

---

## 4. 关键实现与架构取舍

| 主题 | 决策 |
| --- | --- |
| **`core` 不依赖 `tool`** | 执行后端名由 `com.qualityos.core.delegation.ExecutionBackendBinding` 持有（默认 `local`）。`CommandExecutionBackend` 与三个实现留在 `qualityos-tool`。只有生产 `ToolConfiguration` 在选出后端后 `bind`。测试不绑定 `docker`。`ArchitectureTest` 4/4 |
| **失败关闭** | `backend=docker` 时镜像拒绝、网络非法、守护进程不健康、工作区缺失，一律抛 `ContainerSandboxException`，不回落本机进程。`backend=k8s` 注册 `KubernetesPodBackend`，`launch` 恒为 `SANDBOX_BACKEND_UNAVAILABLE`（本 PRD 的桩） |
| **argv** | Docker 参数是 `List<String>`：`--rm`、`--name qos-run-<8 hex>`、`--read-only`、`--tmpfs`、`--cap-drop=ALL`、`--security-opt=no-new-privileges`、`--cpus`、`--memory`、`--pids-limit`、`--user=65534:65534`、`--network`。挂载是 `workspace.toString() + ":/workspace:rw"`。超时与取消走 `docker kill` 再 `docker rm -f`，清理异常吞掉并记日志，不等待；静态排空线程不关闭 |
| **深度** | 去掉 `DelegationTools.requireRunContext` 里「已有 `parentRunId` 就拒绝」的挡板。深度改在 `DefaultDelegationServiceImpl` / `DelegationPolicy.requireEffectiveDepth`。`max_depth > 1` 时 `AgentLoader` 保留 `delegate_task` / `query_work_order`；`max_depth` 为空或 ≤1 时这两个名字仍从可委派清单里拿掉。旧的 8 参 `resolveGrant` 继续把嵌套委派工具跳过，既有 `DelegationPolicyTest` 不改语义 |
| **链路** | 根运行链为空。工单与子 `RunContext.delegationChain` 都是父链 + 父画像名 + 目标画像名。`A→B` 存 `["A","B"]`。`withStatus` 走 32 参主构造，不丢掉链与后端 |
| **异步** | 全局 `asyncEnabled` 仍先判。画像 `allowAsync=false` → `ASYNC_MODE_DISABLED`。剩余预算 ≤ 0 → `BUDGET_EXHAUSTED`。子预算是 `min(请求的 asyncBudgetMs, 剩余预算)`。子线程名 `qualityos-delegation-async-`。不注册第二个 `TaskDecorator` |
| **审计** | `WorkOrderView` 增加 `delegationChain` 与 `executionBackend`。`TraceAuditView` 增加 `workOrders`，保留 4 参兼容构造。控制器保留 3 参兼容构造 |
| **工作区** | 同 Agent 写仍是 `DIRECTORY`。跨 Agent 写用 `GIT_WORKTREE`，源是活动 `TaskWorkspaceContext.sourceRepoPath()`，否则是 `DelegationConfiguration` 从 `file-change.allowed-repo-roots` 第一项注入的路径，`baseRef` 为 `HEAD`。`application.yaml` 的允许根默认仍是空列表 |
| **默认后端** | `qualityos.sandbox.shell.backend` 默认 `local`，与 `sandbox.admin` 并列。未知值启动期 `IllegalStateException` |

---

## 5. 改动范围

### 新增

- `qualityos-core`：`delegation/ExecutionBackendBinding.java`
- `qualityos-tool`：`CommandExecutionBackend`、`LocalProcessBackend`、`DockerSandboxBackend`、`KubernetesPodBackend`、`ContainerSandboxProperties`、`ContainerSandboxException`
- `qualityos-storage`：双轨 `V28__delegation_cross_agent_and_sandbox.sql`、`MigrationV28DelegationSandboxTest`
- `qualityos-tool` 测试：`DockerSandboxBackendTest`、`DockerSandboxBackendIT`
- `qualityos-boot` 测试：`delegation/CrossAgentDelegationSecurityTest`、`delegation/AsyncCrossAgentCancellationAuditTest`、`delegation/DelegationBootSupport`

### 修改（生产）

- `WorkOrder`（32 参主构造，29/30 参兼容）、`WorkOrderStore.findByTraceId`、`RunContext.delegationChain`、`Profile.DelegationConfig`（7 参 + `maxDepth` / `allowAsync`，5 参兼容）、`AgentLoader`、`DelegationPolicy`、`DefaultDelegationServiceImpl`
- `WorkOrderEntity` / `JpaWorkOrderStore` / `WorkOrderRepository`
- `DelegationTools`（`@Tool` 在 8 参方法上）、`ShellTools`（经 `CommandExecutionBackend` 启动，首行仍是 `sandbox.enforce`）
- `ToolConfiguration`、`DelegationConfiguration`、`application.yaml`
- `WorkOrderView`、`TraceAuditView`、`AuditQueryApiController`

**未改**：`.specify/memory/constitution.md`、历史迁移 V1–V27、前端（本 Feature 无 UI）。`.specify/feature.json` 被 `.specify/.gitignore` 忽略，不入库。

---

## 6. 与 023 / 025 / 039 的兼容

1. `DelegationSettings` 的紧凑构造仍把 `maxDepth` 夹到至少 1，本 Feature 没有改这个下界。
2. 同 Agent `A→A` 的深度 1 回归由 `sameAgentLoopIsNotACycle` 钉住：链记为 `["A","A"]`，不是 `CYCLE_DETECTED`。
3. `delegate_task` 的 6 参重载仍存在且**不是** `@Tool`，转发给 8 参。描述测试改为读取 8 参方法上的注解。
4. 子运行再委派不再被工具层拦截。`DelegationToolsTest#childRunReachesDelegationService` 断言子运行会调用 `dispatch`。深度不够时由委派服务拒绝。
5. Shell 仍复用 039 的排空、`CommandResult` 与 045 的 `StreamingOutputPump`。`shell` 的第一行字节码仍是 `sandbox.enforce`。

---

## 7. 遗留项与说明

1. **TC-Q06-03 本机未跑真实容器**。`DockerSandboxBackendIT` 在无守护进程时跳过，全量门禁因此多 1 个 skipped。有 Docker 与允许镜像的环境应再跑这一条，确认大 stdout 截断、2 秒超时 `TIMED_OUT`，以及 `docker ps -a` 没有 `qos-run-*` 残留。
2. **Windows 挂载路径**。argv 使用 `Path.toString()`，在 Windows 上是反斜杠。守护进程若按 Linux 路径解析 `-v`，这条挂载可能失败。当前默认后端是 `local`，且本机 IT 未执行，此项留到有 Docker 的环境再证。
3. **PostgreSQL 未做实库回放**。V28 只做脚本同构断言，与既有 3 条 PG IT 一样。上线前应在 CI 的 PostgreSQL service 上跑完整 `V1→V28`。
4. **K8s 只有失败关闭的桩**。`KubernetesPodBackend.launch` 恒抛 `SANDBOX_BACKEND_UNAVAILABLE`，不创建 Pod。
5. **跨 Agent Git 源默认是空的**。`allowed-repo-roots: []` 未改。未配置根、且当前没有任务工作区源路径时，跨 Agent 写工单会被 `WRITE_REQUIRES_TASK_WORKSPACE` 拒绝。这是有意的失败关闭，不是静默退回主机目录。

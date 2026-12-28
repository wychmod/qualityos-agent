# Feature Specification: Container Execution Sandbox & Controlled Cross-Agent Delegation

**Feature Branch**: `071-container-sandbox-delegation`

**Created**: 2026-12-28

**Status**: Ready for Implementation

**Input**: PRD-Q06 (`docs/requirements/qualityos/Q06-container-sandbox-and-delegation.md`) — Isolate AI-generated test execution inside resource-capped Docker containers (`CommandExecutionBackend` SPI + `DockerSandboxBackend`, fail-closed without silent host fallback, preserving 039 `ShellTools.CommandResult` contract) and upgrade 023 delegation to support controlled cross-Agent and async work orders with 3-way permission intersection, Git Worktree write gating, cycle detection (`CYCLE_DETECTED`), bounded depth (`<= 2`, `DEPTH_LIMIT_EXCEEDED`), parent-to-child cancellation cascade, and Flyway V28 audit schema.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Hardened Docker Execution Sandbox (`CommandExecutionBackend` SPI) (Priority: P1)

As a QA platform security engineer running AI-generated `mvn test`, `pytest`, and `npx playwright test` commands, I want `ShellTools` to execute inside hardened ephemeral Docker containers with read-only rootfs, CPU/memory/PID caps, dropped capabilities, offline networking by default, allowlisted runner images, workspace-only bind mount, and guaranteed `docker kill`/`rm -f` cleanup on timeout, failing closed if Docker is unavailable.

**Why this priority**: Running AI-authored test code directly on the host exposes host files, memory, CPU, and internal networks.

**Independent Test**: `TC-Q06-01`, `TC-Q06-02`, and `TC-Q06-03` pass — argv contract asserts all hardening flags, disallowed image & out-of-workspace `workDir` rejected, unavailable daemon throws `SANDBOX_BACKEND_UNAVAILABLE` with 0 local fallback calls, and live Docker IT confirms non-zero output truncation and zero zombie containers after timeout.

**Acceptance Scenarios**:

1. **Given** `backend = docker` is configured with allowlisted image prefix `registry.internal/qa-runner:*`, **When** `DockerSandboxBackend` constructs the container command for an active `TaskWorkspace`, **Then** argv contains `--rm`, `--read-only`, `--cap-drop=ALL`, `--security-opt=no-new-privileges`, `--pids-limit`, `--memory`, `--cpus`, `--user`, `--network=none` (default), and mounts only the canonical (`toRealPath()`) active `TaskWorkspace` to `/workspace`; missing `TaskWorkspaceContext`, disallowed/leading-`-` images, or paths outside `TaskWorkspace` (including `/`, `/var/run/docker.sock`, `/etc`, `/proc`, `/sys`) are rejected immediately.
2. **Given** `backend = docker` is enabled and the Docker daemon is unreachable, **When** `shell` executes, **Then** it fails closed with `SANDBOX_BACKEND_UNAVAILABLE` and `LocalProcessBackend` is invoked `0` times.
3. **Given** a real Docker daemon is available (Docker IT), **When** a container runs a command exiting non-zero with large output or `sleep 60` under a 2s timeout, **Then** bounded head/tail stdout+stderr, truncation flags, and `terminationStatus == "TIMED_OUT"` match 039 `ShellTools.CommandResult` semantics and timed-out containers are killed/removed with `0` leftovers in `docker ps -a`.

---

### User Story 2 - Cross-Agent Permission Intersection, Cycle Detection & Worktree Write Gating (Priority: P1)

As a QA lead orchestrating specialized `qa-planner`, `qa-generator`, and `qa-healer` Agents, I want an Agent to delegate only to explicitly declared `allowed_delegates`, enforce 3-way tool intersection (zero privilege escalation), reject delegation cycles and excessive depth, and require an active isolated `TaskWorkspace` for any write-capable child work order.

**Why this priority**: Enables multi-role QA collaboration safely without letting a read-only orchestrator escalate permissions through a write-capable child Agent.

**Independent Test**: `TC-Q06-04` and `TC-Q06-05` pass — read-only parent delegating to write-capable child denies `write_file`, write-granted child without `TaskWorkspace` fails with `WRITE_REQUIRES_TASK_WORKSPACE`, write with Git Worktree succeeds cleanly, cross-Agent cycle `A -> B -> A` fails with existing `DelegationRejectionReason.CYCLE_DETECTED` (preserving 023 same-Agent depth-1 `A -> A`), and depth > `maxDepth` fails with existing `DelegationRejectionReason.DEPTH_LIMIT_EXCEEDED`.

**Acceptance Scenarios**:

1. **Given** `qa-orchestrator` holds read-only tools and delegates to `qa-generator` (which declares read + write tools) without granting write permissions, **When** `qa-generator` invokes `write_file`, **Then** `ToolExecutor` returns `DENIED`.
2. **Given** a parent grants write permission to a cross-Agent child without an active `TaskWorkspace`, **When** delegation is requested, **Then** it is rejected with `WRITE_REQUIRES_TASK_WORKSPACE`; once bound to an isolated Git Worktree `TaskWorkspace`, writes succeed inside the worktree without mutating the primary workspace.
3. **Given** cross-Agent delegation chain `A -> B -> A` or depth exceeding `maxDepth` (default 1, hard cap 2), **When** `B` attempts to delegate to `A` (or exceed depth), **Then** it fails immediately with `CYCLE_DETECTED` or `DEPTH_LIMIT_EXCEEDED` (`0` child LLM calls).

---

### User Story 3 - Async Cross-Agent Work Orders, Cancellation Cascade & Unified Trace Audit (Priority: P2)

As a QA engineer cancelling a slow multi-agent run, I want parent cancellation to cascade immediately to all in-flight async child work orders and all parent+child `llm_calls` / `tool_invocations` / `work_orders` to reconcile under a single `traceId` with `delegation_chain` and `execution_backend` recorded in V28 (alongside existing V12 `target_profile_name`).

**Why this priority**: Prevents runaway token spend on orphaned child Agents and preserves end-to-end auditability.

**Independent Test**: `TC-Q06-06` passes — parent spawns 2 async cross-Agent work orders then cancels; both children converge to `CANCELLED` within bounded time and `GET /api/v1/audit/traces/{traceId}` returns parent + child audit rows and `workOrders`.

**Acceptance Scenarios**:

1. **Given** a parent run dispatches 2 async cross-Agent child work orders, **When** the parent run is cancelled, **Then** both child work orders and their underlying child runs converge to `CANCELLED` within bounded time.
2. **Given** parent and child runs execute under one root request, **When** querying `GET /api/v1/audit/traces/{traceId}`, **Then** all parent and child `llm_calls`, `tool_invocations`, and visibility-filtered `workOrders` (with `parentRunId`, `workOrderId`, `targetProfileName`, `delegationChain`, `executionBackend`) are returned together.

---

### Edge Cases

- What if `allowed_delegates` is omitted in `AGENT.md`? Empty allowlist = cross-Agent delegation denied (fail-closed; preserves 023 same-Agent read-only default).
- What if a command string contains shell metacharacters (`; rm -rf /`, `$(...)`)? `DockerSandboxBackend` passes arguments strictly via `ProcessBuilder` `List<String>` argv array (never concatenating into host `sh -c`).
- What if container outputs 100 MiB of logs? Output draining reuses 039 bounded head/tail `StreamingOutputPump` so host JVM heap stays bounded.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST abstract `CommandExecutionBackend` SPI (returning `LaunchedCommand(Process, AutoCloseable cleanup)`) underneath `ShellTools` while keeping `sandbox.enforce(...)` as the first bytecode access in `ShellTools.shell` (`ToolSandboxWiringTest`) and preserving 039 `ShellTools.CommandResult` + 045 `StreamingOutputPump` verbatim, keeping `LocalProcessBackend`, implementing `DockerSandboxBackend`, and declaring a `KubernetesPodBackend` SPI interface + configuration model.
- **FR-002**: `DockerSandboxBackend` MUST enforce `--rm`, `--read-only`, `--tmpfs /tmp:...`, `--cap-drop=ALL`, `--security-opt=no-new-privileges`, `--cpus`, `--memory`, `--pids-limit`, non-root `--user`, `--network=none` (unless explicit validated `(projectId, env)` network configured matching `^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$`), allowlisted non-`-` image prefixes, canonical (`toRealPath()`) active `TaskWorkspace`-only mount (failing closed with `WORKDIR_OUTSIDE_TASK_WORKSPACE` when `TaskWorkspaceContext.current() == null` or targeting `/`, `/var/run/docker.sock`, `/etc`, `/proc`, `/sys`), `ProcessBuilder` argv array construction, and `docker kill` + `docker rm -f` cleanup on timeout/cancel.
- **FR-003**: When `backend=docker` is configured and Docker is unavailable or the image is disallowed, execution MUST fail closed (`SANDBOX_BACKEND_UNAVAILABLE` / `IMAGE_NOT_ALLOWED`) and NEVER fall back to `LocalProcessBackend`.
- **FR-004**: `AGENT.md` (`Profile.DelegationConfig`) and `DelegationPolicy` MUST support `allowed_delegates` shorthand (mapped alongside existing `allowed_targets`, default empty = deny cross-Agent), `max_depth` (default 1, hard cap 2), `allow_async`, `delegationChain` (profile-name list) cross-Agent cycle detection reusing existing `DelegationRejectionReason.CYCLE_DETECTED` (preserving 023 same-Agent depth-1 `A -> A`), depth cap reusing `DEPTH_LIMIT_EXCEEDED`, removal of the hardcoded depth-1 blockers (allowing `delegate_task`/`query_work_order` in child `effectiveTools` only when `nextDepth < effectiveMaxDepth`), and 3-way tool intersection (`callerEffectiveTools ∩ targetProfileTools ∩ delegationAllowlist ∩ requestedTools ∩ catalog`).
- **FR-005**: Write-capable child work orders MUST require an active `TaskWorkspace` (`WRITE_REQUIRES_TASK_WORKSPACE`, supporting reusing an active workspace or creating `TaskWorkspaceType.GIT_WORKTREE`); `DelegationMode.ASYNC` cross-Agent work orders MUST check global + profile `allow_async`, cap `asyncBudgetMs` to remaining parent budget, transfer `Permit` & cascade cleanup to the child virtual thread's `finally`, cascade cancellation from parent to children, persist `delegation_chain_json` & `execution_backend` via dual-track Flyway `V28__delegation_cross_agent_and_sandbox.sql` (reusing V12 `target_profile_name`), and surface visibility-filtered `workOrders` in `TraceAuditView`.

### Key Entities

- **CommandExecutionBackend**: SPI implemented by `LocalProcessBackend`, `DockerSandboxBackend`, and reserved `KubernetesPodBackend`.
- **ContainerSandboxConfig**: Resource limits, image allowlist prefixes, non-root user, per-`(projectId, env)` network map, and timeout kill grace settings.
- **DelegationChain**: Ordered immutable list of Agent names along the active call stack used for cycle and depth checks.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 100% of container invocations enforce all security flags and `0` unavailable-Docker requests fall back to host execution.
- **SC-002**: `0` privilege escalations, `0` unstopped delegation cycles, and `0` host-workspace writes without an active `TaskWorkspace`.
- **SC-003**: `TC-Q06-01` through `TC-Q06-06` and all existing 023, 025, and 039 regression tests pass with `0` failures.

## Assumptions

- Depends on Q02 (`067`) for `(projectId, env)` network mapping and isolation.
- Flyway version is **V28** (`V28__delegation_cross_agent_and_sandbox.sql`).
- Live Docker IT (`TC-Q06-03`) uses conditional Docker availability probe (`assumeTrue` when local machine has no Docker daemon, documented in `acceptance-report.md`; CI Linux runner executes it live).

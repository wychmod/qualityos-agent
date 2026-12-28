# Tasks: Container Execution Sandbox & Controlled Cross-Agent Delegation (PRD-Q06)

**Input**: Design documents from `specs/071-container-sandbox-delegation/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/sandbox-and-delegation-contract.md`

## Mandatory Execution Guardrails
- Construct ALL Docker CLI calls via `ProcessBuilder(List<String>)` argv arrays — NEVER `sh -c` string concatenation.
- Keep `sandbox.enforce(...)` as the FIRST bytecode access inside `ShellTools.shell(String, List<String>)` (`ToolSandboxWiringTest`); update `ToolSandboxWiringTest.EXEMPTIONS` when adding `mode`/`asyncBudgetMs` parameters to `DelegationTools.delegateTask(...)`.
- NEVER fall back to `LocalProcessBackend` when `backend=docker` fails or Docker daemon is unreachable; fail closed when `TaskWorkspaceContext.current() == null`.
- NEVER hold `synchronized` locks while running or killing containers; return `LaunchedCommand(Process, AutoCloseable cleanup)` from `CommandExecutionBackend` to reuse 039 `drain` + `ShellTools.CommandResult` + 045 `StreamingOutputPump` verbatim.
- Reuse existing `DelegationRejectionReason.CYCLE_DETECTED` & `DEPTH_LIMIT_EXCEEDED` and V12 `work_orders.target_profile_name` (do NOT create duplicate columns/indexes/enum constants).
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Foundational Schema & SPIs (V28)

- [ ] T001 Create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V28__delegation_cross_agent_and_sandbox.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V28__delegation_cross_agent_and_sandbox.sql` adding ONLY `delegation_chain_json`, `execution_backend`, and `idx_work_orders_target_profile` (reusing existing V12 `target_profile_name` and `idx_work_orders_parent_run`)
- [ ] T002 [P] Create `CommandExecutionBackend` (returning `LaunchedCommand(Process, AutoCloseable cleanup)`), `ContainerSandboxProperties`, `ContainerSandboxException`, and `KubernetesPodBackend` stub in `qualityos-tool/src/main/java/com/qualityos/tool/builtin/`
- [ ] T003 [P] Add `TARGET_AGENT_NOT_ALLOWED` and `WRITE_REQUIRES_TASK_WORKSPACE` to `DelegationRejectionReason` (reusing existing `CYCLE_DETECTED` & `DEPTH_LIMIT_EXCEEDED`), add `delegationChain` to `RunContext`, and add `delegationChain` & `executionBackend` to `WorkOrder` (keeping 29/30-arg compat ctors) in `qualityos-core/src/main/java/com/qualityos/core/`
- [ ] T004 Map `delegation_chain_json` and `execution_backend` on `WorkOrderEntity` and `JpaWorkOrderStore` (reusing V12 `target_profile_name`) in `qualityos-storage/src/main/java/com/qualityos/storage/`
- [ ] T005 [P] Add V28 migration test in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV28DelegationSandboxTest.java`

---

## Phase 2: User Story 1 - Hardened Docker Execution Sandbox (Priority: P1) 🎯 MVP

**Goal**: `ShellTools` routes to `LocalProcessBackend` or hardened `DockerSandboxBackend`, failing closed without host fallback and cleaning up containers on timeout/cancel.
**Independent Test**: `TC-Q06-01`, `TC-Q06-02`, and `TC-Q06-03` pass.

- [ ] T006 [US1] Create `LocalProcessBackend` wrapping `ProcessBuilderShellLauncher` and update `ShellTools` to keep `sandbox.enforce(...)` as first bytecode call (`ToolSandboxWiringTest`), then launch via `CommandExecutionBackend` and reuse 039 `drain` + `ShellTools.CommandResult` + 045 `StreamingOutputPump` verbatim in `qualityos-tool/src/main/java/com/qualityos/tool/builtin/`
- [ ] T007 [US1] Implement `DockerSandboxBackend` building the exact hardened argv (`--rm`, `--name qos-run-<id>`, `--read-only`, `--tmpfs`, `--cap-drop=ALL`, `--security-opt=no-new-privileges`, `--cpus`, `--memory`, `--pids-limit`, `--user`, `--network=none` or validated `envNetworks` matching `^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$`, canonical `toRealPath()` active `TaskWorkspace` mount failing closed on `null` or `/`, `/var/run/docker.sock`, `/etc`, `/proc`, `/sys`), checking image allowlist & non-leading-`-` regex (`IMAGE_NOT_ALLOWED`), checking daemon health (`SANDBOX_BACKEND_UNAVAILABLE`), and returning a `cleanup` hook running `docker kill` + `docker rm -f` on timeout/cancel in `qualityos-tool/src/main/java/com/qualityos/tool/builtin/DockerSandboxBackend.java`
- [ ] T008 [US1] Wire `qualityos.sandbox.shell.*` properties (bracketed `env-networks` map keys) in `qualityos-boot/src/main/resources/application.yaml` and register `ContainerSandboxProperties` + fail-closed `CommandExecutionBackend` bean in `qualityos-boot/src/main/java/com/qualityos/boot/tool/ToolConfiguration.java`
- [ ] T009 [P] [US1] Implement `TC-Q06-01` (argv hardening flags, image allowlist & leading-`-` denial, null/out-of-workspace denial) and `TC-Q06-02` (unavailable daemon -> `SANDBOX_BACKEND_UNAVAILABLE`, `LocalProcessBackend` calls = 0) in `qualityos-tool/src/test/java/com/qualityos/tool/builtin/DockerSandboxBackendTest.java`
- [ ] T010 [P] [US1] Implement `TC-Q06-03` conditional real Docker IT (non-zero large stdout head/tail truncation + `sleep 60` under 2s timeout -> `"TIMED_OUT".equals(result.terminationStatus())` and `docker ps -a` 0 leftover containers) in `qualityos-tool/src/test/java/com/qualityos/tool/builtin/DockerSandboxBackendIT.java`

---

## Phase 3: User Story 2 - Cross-Agent Intersection, Cycle Detection & Worktree Gating (Priority: P1)

**Goal**: Explicit `allowed_delegates`, 3-way tool intersection (zero privilege escalation), cycle & depth caps, and mandatory `TaskWorkspace` for writes.
**Independent Test**: `TC-Q06-04` and `TC-Q06-05` pass.

- [ ] T011 [US2] Extend existing `Profile.DelegationConfig` (keep 5-arg compat ctor!) with `Integer maxDepth` (cap `0..2`) & `boolean allowAsync`, update `AgentLoader` to parse `allowed_delegates` shorthand (mapped to `DelegationTargetRule` alongside `allowed_targets`), `max_depth`, `allow_async` and retain `delegate_task`/`query_work_order` when `max_depth > 1`, and remove the `context.parentRunId() != null` blocker in `DelegationTools.requireRunContext()` (updating `ToolSandboxWiringTest.EXEMPTIONS` for `delegateTask` `mode`/`asyncBudgetMs` params) in `qualityos-core/` & `qualityos-tool/`
- [ ] T012 [US2] Update `DelegationPolicy` and `DefaultDelegationServiceImpl` to enforce `allowed_delegates` allowlist (`TARGET_AGENT_NOT_ALLOWED`), 3-way tool intersection (`callerEffectiveTools ∩ targetProfileTools ∩ delegationAllowlist ∩ requestedTools ∩ catalog`, allowing `delegate_task`/`query_work_order` in child only when `nextDepth < effectiveMaxDepth`), cross-Agent `delegationChain` cycle detection (`CYCLE_DETECTED`, preserving 023 same-Agent depth-1 `A -> A`), depth cap (`DEPTH_LIMIT_EXCEEDED`), and `WRITE_REQUIRES_TASK_WORKSPACE` + active/`GIT_WORKTREE` workspace allocation in `qualityos-core/src/main/java/com/qualityos/core/delegation/`
- [ ] T013 [P] [US2] Implement `TC-Q06-04` (read-only parent -> write-capable child denies `write_file`; write without workspace rejected; write inside isolated Git Worktree succeeds without mutating primary workspace) and `TC-Q06-05` (cross-Agent cycle `A -> B -> A` -> `CYCLE_DETECTED` and depth > `maxDepth` -> `DEPTH_LIMIT_EXCEEDED` with 0 child LLM calls; 023 same-Agent depth-1 `A -> A` regression stays green) in `qualityos-boot/src/test/java/com/qualityos/boot/delegation/CrossAgentDelegationSecurityTest.java`

---

## Phase 4: User Story 3 - Async Cross-Agent Work Orders, Cancellation Cascade & Trace Audit (Priority: P2)

**Goal**: Async cross-Agent work orders share parent budget/deadline, cascade cancellation from parent to children, and reconcile under one `traceId`.
**Independent Test**: `TC-Q06-06` passes.

- [ ] T014 [US3] Implement true `DelegationMode.ASYNC` branch in `DefaultDelegationServiceImpl` (checking global `asyncEnabled` + `parent.delegation().allowAsync()`, capping `asyncBudgetMs` to remaining parent budget, returning `RUNNING` without `pauseForChild`/`awaitChild`, transferring `Permit` & cascade cleanup to child virtual thread's `finally`, settling terminal status/tokens/duration on exit, propagating `RuntimeContextSnapshot` & `CancellationToken` cascade, and persisting `delegation_chain_json` & `execution_backend`) in `qualityos-core/src/main/java/com/qualityos/core/delegation/DefaultDelegationServiceImpl.java`
- [ ] T015 [US3] Expose `delegationChain` & `executionBackend` on `WorkOrderView` (alongside existing `targetProfileName`), add `List<WorkOrderView> workOrders` to `TraceAuditView` (keep 4-arg compat ctor), and inject optional `WorkOrderStore` into `AuditQueryApiController` (keep 3-arg compat ctor) filtering `workOrders` via `visible(principal, order.parentSessionId(), visibility)` in `qualityos-web/src/main/java/com/qualityos/web/api/`
- [ ] T016 [P] [US3] Implement `TC-Q06-06` (parent spawns 2 async cross-Agent work orders, cancels parent -> both converge `CANCELLED`; `GET /api/v1/audit/traces/{traceId}` reconciles parent + children) in `qualityos-boot/src/test/java/com/qualityos/boot/delegation/AsyncCrossAgentCancellationAuditTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [ ] T017 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across `TC-Q06-01`..`06`, 023, 025, and 039 regressions
- [ ] T018 Write `specs/071-container-sandbox-delegation/acceptance-report.md` and check `[x]` for Q06 in `docs/requirements/qualityos/README.md`

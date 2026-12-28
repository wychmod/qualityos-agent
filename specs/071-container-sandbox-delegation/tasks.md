# Tasks: Container Execution Sandbox & Controlled Cross-Agent Delegation (PRD-Q06)

**Input**: Design documents from `specs/071-container-sandbox-delegation/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/sandbox-and-delegation-contract.md`

## Mandatory Execution Guardrails
- Construct ALL Docker CLI calls via `ProcessBuilder(List<String>)` argv arrays — NEVER `sh -c` string concatenation.
- NEVER fall back to `LocalProcessBackend` when `backend=docker` fails or Docker daemon is unreachable.
- NEVER hold `synchronized` locks while running or killing containers; keep 039 bounded head/tail `StreamingOutputPump` draining.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Foundational Schema & SPIs (V28)

- [ ] T001 Inspect `V12__work_orders.sql` exact columns, then create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V28__delegation_cross_agent_and_sandbox.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V28__delegation_cross_agent_and_sandbox.sql`
- [ ] T002 [P] Create `CommandExecutionBackend`, `ContainerSandboxProperties`, `ContainerSandboxException`, and `KubernetesPodBackend` stub in `qualityos-tool/src/main/java/com/qualityos/tool/builtin/`
- [ ] T003 [P] Add `DELEGATION_CYCLE_DETECTED`, `DELEGATION_DEPTH_EXCEEDED`, `TARGET_AGENT_NOT_ALLOWED`, and `WRITE_REQUIRES_TASK_WORKSPACE` to `DelegationRejectionReason`, plus `targetAgent` and `delegationChain` to `WorkOrder` in `qualityos-core/src/main/java/com/qualityos/core/delegation/`
- [ ] T004 Map `target_agent`, `delegation_chain_json`, and `execution_backend` on `WorkOrderEntity` and `JpaWorkOrderStore` in `qualityos-storage/src/main/java/com/qualityos/storage/`
- [ ] T005 [P] Add V28 migration test in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV28DelegationSandboxTest.java`

---

## Phase 2: User Story 1 - Hardened Docker Execution Sandbox (Priority: P1) 🎯 MVP

**Goal**: `ShellTools` routes to `LocalProcessBackend` or hardened `DockerSandboxBackend`, failing closed without host fallback and cleaning up containers on timeout/cancel.
**Independent Test**: `TC-Q06-01`, `TC-Q06-02`, and `TC-Q06-03` pass.

- [ ] T006 [US1] Create `LocalProcessBackend` wrapping `ProcessBuilderShellLauncher` and update `ShellTools` to execute via `CommandExecutionBackend` while preserving 039 `ShellExecutionResult` and `StreamingOutputPump` verbatim in `qualityos-tool/src/main/java/com/qualityos/tool/builtin/`
- [ ] T007 [US1] Implement `DockerSandboxBackend` building the exact hardened argv (`--rm`, `--name qos-run-<id>`, `--read-only`, `--tmpfs`, `--cap-drop=ALL`, `--security-opt=no-new-privileges`, `--cpus`, `--memory`, `--pids-limit`, `--user`, `--network=none` or `(projectId, env)` network, active `TaskWorkspace` mount only), checking image allowlist (`IMAGE_NOT_ALLOWED`), checking daemon health (`SANDBOX_BACKEND_UNAVAILABLE`), and running `docker kill` + `docker rm -f` in `finally` on timeout/cancel in `qualityos-tool/src/main/java/com/qualityos/tool/builtin/DockerSandboxBackend.java`
- [ ] T008 [US1] Wire `qualityos.sandbox.shell.*` properties in `qualityos-boot/src/main/resources/application.yaml` and bean selection in `qualityos-boot/src/main/java/com/qualityos/boot/tool/ToolConfiguration.java` (fail-closed when `backend=docker`, zero fallback to local)
- [ ] T009 [P] [US1] Implement `TC-Q06-01` (argv hardening flags, image allowlist denial, out-of-workspace denial) and `TC-Q06-02` (unavailable daemon -> `SANDBOX_BACKEND_UNAVAILABLE`, `LocalProcessBackend` calls = 0) in `qualityos-tool/src/test/java/com/qualityos/tool/builtin/DockerSandboxBackendTest.java`
- [ ] T010 [P] [US1] Implement `TC-Q06-03` conditional real Docker IT (non-zero large stdout head/tail truncation + `sleep 60` under 2s timeout -> `timedOut=true` and `docker ps -a` 0 leftover containers) in `qualityos-tool/src/test/java/com/qualityos/tool/builtin/DockerSandboxBackendIT.java`

---

## Phase 3: User Story 2 - Cross-Agent Intersection, Cycle Detection & Worktree Gating (Priority: P1)

**Goal**: Explicit `allowed_delegates`, 3-way tool intersection (zero privilege escalation), cycle & depth caps, and mandatory `TaskWorkspace` for writes.
**Independent Test**: `TC-Q06-04` and `TC-Q06-05` pass.

- [ ] T011 [US2] Extend `Profile` and `AgentLoader` to parse `delegation.allowed_delegates`, `delegation.max_depth` (default 1, cap 2), and `delegation.allow_async` (default false) from `AGENT.md` in `qualityos-core/src/main/java/com/qualityos/core/`
- [ ] T012 [US2] Update `DelegationPolicy` and `DefaultDelegationServiceImpl` to enforce `allowed_delegates` allowlist, 3-way tool intersection (`callerGrant ∩ targetAgentTools ∩ delegationAllowlist`), `delegationChain` cycle detection (`DELEGATION_CYCLE_DETECTED`), depth cap (`DELEGATION_DEPTH_EXCEEDED`), and `WRITE_REQUIRES_TASK_WORKSPACE` in `qualityos-core/src/main/java/com/qualityos/core/delegation/`
- [ ] T013 [P] [US2] Implement `TC-Q06-04` (read-only parent -> write-capable child denies `write_file`; write without workspace rejected; write inside isolated Git Worktree succeeds without mutating primary workspace) and `TC-Q06-05` (cycle `A -> B -> A` and depth > `maxDepth` rejected with 0 child LLM calls) in `qualityos-boot/src/test/java/com/qualityos/boot/delegation/CrossAgentDelegationSecurityTest.java`

---

## Phase 4: User Story 3 - Async Cross-Agent Work Orders, Cancellation Cascade & Trace Audit (Priority: P2)

**Goal**: Async cross-Agent work orders share parent budget/deadline, cascade cancellation from parent to children, and reconcile under one `traceId`.
**Independent Test**: `TC-Q06-06` passes.

- [ ] T014 [US3] Enable controlled async cross-Agent work orders in `DefaultDelegationServiceImpl` using `RuntimeContextSnapshot`, shared parent budget/deadline, parent-to-child `CancellationToken` cascade, and persisting `target_agent` & `delegation_chain` in `qualityos-core/src/main/java/com/qualityos/core/delegation/DefaultDelegationServiceImpl.java`
- [ ] T015 [US3] Expose `targetAgent` and `delegationChain` in `WorkOrderView` and trace audit view (`GET /api/v1/audit/traces/{traceId}`) in `qualityos-web/src/main/java/com/qualityos/web/api/`
- [ ] T016 [P] [US3] Implement `TC-Q06-06` (parent spawns 2 async cross-Agent work orders, cancels parent -> both converge `CANCELLED`; `GET /api/v1/audit/traces/{traceId}` reconciles parent + children) in `qualityos-boot/src/test/java/com/qualityos/boot/delegation/AsyncCrossAgentCancellationAuditTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [ ] T017 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across `TC-Q06-01`..`06`, 023, 025, and 039 regressions
- [ ] T018 Write `specs/071-container-sandbox-delegation/acceptance-report.md` and check `[x]` for Q06 in `docs/requirements/qualityos/README.md`

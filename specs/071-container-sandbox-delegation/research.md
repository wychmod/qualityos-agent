# Research & Technical Decisions: PRD-Q06 (`071-container-sandbox-delegation`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V28** (`V28__delegation_cross_agent_and_sandbox.sql`) per `docs/requirements/qualityos/README.md`.

## R-02: Zero-Dependency Docker CLI via `ProcessBuilder` vs `docker-java`
- **Decision**: Invoke the host `docker` CLI via `ProcessBuilder` with explicit `List<String>` argv arrays via `CommandExecutionBackend` returning `LaunchedCommand(Process, AutoCloseable cleanup)`, so `ShellTools` keeps `sandbox.enforce(...)` as its first bytecode call (`ToolSandboxWiringTest`) and reuses 039 `drain` + 045 `StreamingOutputPump` + `ShellTools.CommandResult` verbatim.
- **Rationale**: Zero external Netty/Apache HttpClient/`docker-java` dependency bloat or CVEs, works identically on Linux/macOS/Windows Docker Desktop, and avoids duplicating 039/045 output draining & deadline logic.

## R-03: Strict Fail-Closed Backend Selection
- **Decision**: `qualityos.sandbox.shell.backend` defaults to `local` for dev/existing tests; when set to `docker`, `ToolConfiguration` wires ONLY `DockerSandboxBackend` (no fallback chain). Unreachable daemon, missing `TaskWorkspaceContext`, or unallowlisted/leading-`-` image throws `ContainerSandboxException(SANDBOX_BACKEND_UNAVAILABLE | IMAGE_NOT_ALLOWED | WORKDIR_OUTSIDE_TASK_WORKSPACE)`.
- **Rationale**: Eliminates the catastrophic security bug where a misconfigured container daemon silently runs untrusted AI scripts directly on the CI runner host.

## R-04: Three-Way Delegation Intersection, Depth-2 Unlocking & Cycle Prevention
- **Decision**:
  - Effective child tools = `callerEffectiveTools (RunContext.toolGrant() / parent.allDeclaredTools()) ∩ targetProfile.tools ∩ delegationAllowlist ∩ requestedTools ∩ catalog`, closing any privilege-escalation hole where a restricted parent delegates to a broader child.
  - Remove the 4 depth-1 hard blockers (`DelegationTools.requireRunContext` `parentRunId != null`, `AgentLoader` stripping `delegate_task`/`query_work_order`, `DelegationPolicy` forbidding delegation tools when `nextDepth < effectiveMaxDepth`, and hardcoded `maxDepth=1`).
  - Maintain `delegationChain` (profile-name list, e.g., `["qa-orchestrator", "qa-generator"]`) on `RunContext` and `WorkOrder`: if `!target.equals(parent) && delegationChain.contains(target)` -> reject using existing `DelegationRejectionReason.CYCLE_DETECTED` (preserving 023 same-Agent depth-1 `A -> A`); if `nextDepth > effectiveMaxDepth` (capped at `2`) -> reject using existing `DelegationRejectionReason.DEPTH_LIMIT_EXCEEDED`.
  - If any effective child tool has mutating `SideEffectClass`, require non-null active `TaskWorkspace` (reusing active `TaskWorkspaceContext` or creating `TaskWorkspaceType.GIT_WORKTREE`) -> else `WRITE_REQUIRES_TASK_WORKSPACE`.
  - Implement true `DelegationMode.ASYNC` branch in `DefaultDelegationServiceImpl`: check global `asyncEnabled` + `parent.delegation().allowAsync()`, cap `asyncBudgetMs` to remaining parent budget, return `RUNNING` without `pauseForChild`/`awaitChild`, transfer `Permit` & cascade cleanup to the child virtual thread's `finally`, and link child `CancellationToken` to parent so cancelling parent cascades immediately.
- **Rationale**: Cleanly unlocks Q07 multi-role QA workflows while preserving all 023/025 safety invariants and reusing V12 `target_profile_name`.

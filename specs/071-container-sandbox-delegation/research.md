# Research & Technical Decisions: PRD-Q06 (`071-container-sandbox-delegation`)

## R-01: Flyway Version Alignment
- **Decision**: Use **V28** (`V28__delegation_cross_agent_and_sandbox.sql`) per `docs/requirements/qualityos/README.md`.

## R-02: Zero-Dependency Docker CLI via `ProcessBuilder` vs `docker-java`
- **Decision**: Invoke the host `docker` CLI via `ProcessBuilder` with explicit `List<String>` argv arrays, reusing 039 `StreamingOutputPump` for bounded stdout/stderr draining and uniform deadline enforcement.
- **Rationale**: Zero external Netty/Apache HttpClient/`docker-java` dependency bloat or CVEs, works identically on Linux/macOS/Windows Docker Desktop, and reuses 100% of 039's battle-tested bounded output & timeout infrastructure.

## R-03: Strict Fail-Closed Backend Selection
- **Decision**: `qualityos.sandbox.shell.backend` defaults to `local` for dev/existing tests; when set to `docker`, `ShellTools` wires ONLY `DockerSandboxBackend` (no fallback chain). Unreachable daemon or unallowlisted image throws `ContainerSandboxException(SANDBOX_BACKEND_UNAVAILABLE | IMAGE_NOT_ALLOWED)`.
- **Rationale**: Eliminates the catastrophic security bug where a misconfigured container daemon silently runs untrusted AI scripts directly on the CI runner host.

## R-04: Three-Way Delegation Intersection & Cycle Prevention
- **Decision**:
  - Effective child tools = `callerEffectiveTools ∩ targetProfile.tools ∩ requestedWorkOrderGrant`.
  - Maintain `delegationChain` (e.g., `["qa-orchestrator", "qa-generator"]`) on `RunContext` and `WorkOrder`; if `delegationChain.contains(targetAgent)` -> reject `DELEGATION_CYCLE_DETECTED`; if `delegationChain.size() >= maxDepth` (capped at `2`) -> reject `DELEGATION_DEPTH_EXCEEDED`.
  - If any effective child tool has mutating `SideEffectClass`, require non-null active `TaskWorkspace` (`TaskWorkspaceContext.current()` or work-order dedicated worktree) -> else `WRITE_REQUIRES_TASK_WORKSPACE`.
  - Link child `CancellationToken` as a listener of parent `CancellationToken` so cancelling parent cascades immediately to all async children.
- **Rationale**: Cleanly unlocks Q07 multi-role QA workflows while preserving all 023/025 safety invariants.

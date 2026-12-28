# Implementation Plan: Container Execution Sandbox & Controlled Cross-Agent Delegation (PRD-Q06)

**Branch**: `071-container-sandbox-delegation` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

1. Introduce `CommandExecutionBackend` SPI (returning `LaunchedCommand(Process, AutoCloseable cleanup)`) in `qualityos-tool/builtin/` bridging cleanly to existing `ShellProcessLauncher` / `ShellTools` (keeping `sandbox.enforce(...)` as first bytecode access for `ToolSandboxWiringTest` and reusing 039 `ShellTools.CommandResult` + 045 `StreamingOutputPump` without duplication). Implement `LocalProcessBackend` (existing behavior), hardened `DockerSandboxBackend` (strict argv array, fail-closed without host fallback, guaranteed `docker kill` + `docker rm -f`), and `KubernetesPodBackend` SPI stub/properties.
2. Extend `qualityos-core/delegation/` (`DelegationPolicy`, `DefaultDelegationServiceImpl`, `DelegationRejectionReason`, `WorkOrder`, `DelegationTools`, `RunContext`), `Profile.DelegationConfig`, `AgentLoader`, `TraceAuditView` / `AuditQueryApiController`, and Flyway **V28** (`V28__delegation_cross_agent_and_sandbox.sql`) to support `allowed_delegates` shorthand in `AGENT.md`, 3-way tool intersection (closing the caller privilege-escalation gap), `delegationChain` cross-Agent cycle detection (reusing `CYCLE_DETECTED` / `DEPTH_LIMIT_EXCEEDED`), `maxDepth <= 2` (removing all 4 hardcoded depth-1 blockers), `WRITE_REQUIRES_TASK_WORKSPACE` + `GIT_WORKTREE` allocation, true `DelegationMode.ASYNC` cross-Agent work orders, and parent-to-child cancellation cascade.

## Technical Context

- **Language/Version**: JDK 21 (Virtual Threads, `ProcessBuilder` argv arrays)
- **Primary Dependencies**: Spring Boot 3.5.16, Spring Data JPA, Flyway V28 — **ZERO new Maven dependencies**
- **Storage**: SQLite & PostgreSQL (`V28__delegation_cross_agent_and_sandbox.sql`)
- **Testing**: JUnit 5, conditional Docker IT (`TC-Q06-03`), `mvn -B clean verify`
- **Constraints**:
  - NEVER build Docker CLI invocations via `sh -c "..."` string concatenation — strictly `List<String>` passed to `ProcessBuilder`
  - NEVER hold `synchronized` locks while executing or killing containers
  - NEVER fall back to `LocalProcessBackend` when `backend=docker` fails

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–IV. JDK 21 / ReAct / Spring AI / Provider | PASS | Pure JDK 21 `ProcessBuilder` + virtual threads |
| V. Single `qualityos-tool` module | PASS | `CommandExecutionBackend` and `DockerSandboxBackend` stay inside `qualityos-tool` |
| VI–VII. Audit & Sandbox first | PASS | Container sandbox strengthens `WhitelistSandbox`; V28 extends `work_orders` audit |
| VIII. Dependency inversion | PASS | Delegation contracts stay in `qualityos-core/delegation`; `core` has zero dependency on `tool` |
| IX. Demonstrable stories | PASS | `TC-Q06-01`..`06` automate every story and security boundary |

## Project Structure

```text
qualityos-tool/src/main/java/com/qualityos/tool/builtin/
├── CommandExecutionBackend.java              # NEW SPI: LaunchedCommand(Process, AutoCloseable cleanup) + backendName()
├── ContainerSandboxProperties.java           # NEW config: backend(local|docker|k8s), imageAllowlist, cpus, memory, pidsLimit, user, tmpfsSize, envNetworks (registered in ToolConfiguration)
├── ContainerSandboxException.java            # NEW errorCode: SANDBOX_BACKEND_UNAVAILABLE | IMAGE_NOT_ALLOWED | WORKDIR_OUTSIDE_TASK_WORKSPACE
├── LocalProcessBackend.java                  # NEW wraps existing ProcessBuilderShellLauncher
├── DockerSandboxBackend.java                 # NEW hardened docker run argv builder + canonical workspace check + forced docker kill/rm -f cleanup hook
├── KubernetesPodBackend.java                 # NEW SPI interface/placeholder throwing SANDBOX_BACKEND_UNAVAILABLE until K8s adapter configured
├── ShellTools.java                           # MODIFY: keep sandbox.enforce(...) as FIRST bytecode call, then launch via CommandExecutionBackend & reuse 039 drain + CommandResult
└── DelegationTools.java                      # MODIFY: remove hardcoded parentRunId != null blocker in requireRunContext(); add mode/asyncBudgetMs params & update ToolSandboxWiringTest.EXEMPTIONS

qualityos-core/src/main/java/com/qualityos/core/
├── profile/Profile.java                      # MODIFY: extend existing DelegationConfig (keep 5-arg compat ctor!) with Integer maxDepth (cap 0..2) & boolean allowAsync
├── agent/AgentLoader.java                    # MODIFY: parse allowed_delegates shorthand (mapped to DelegationTargetRule alongside allowed_targets), max_depth (cap 2), allow_async; allow delegate_task/query_work_order when max_depth > 1
├── run/RunContext.java                       # MODIFY: track List<String> delegationChain (profile names)
└── delegation/
    ├── DelegationRejectionReason.java        # MODIFY: reuse existing CYCLE_DETECTED & DEPTH_LIMIT_EXCEEDED; add TARGET_AGENT_NOT_ALLOWED & WRITE_REQUIRES_TASK_WORKSPACE
    ├── DelegationPolicy.java                 # MODIFY: intersect callerEffectiveTools (RunContext.toolGrant()/parent.allDeclaredTools()) ∩ targetTools ∩ allowlist ∩ requested ∩ catalog; allow delegate_task/query_work_order in child only when nextDepth < effectiveMaxDepth; cross-Agent cycle check (!target.equals(parent) && chain.contains(target))
    ├── WorkOrder.java                        # MODIFY: add List<String> delegationChain & String executionBackend (keep 29/30-arg compat ctors; reuse V12 targetProfileName)
    └── DefaultDelegationServiceImpl.java     # MODIFY: true ASYNC branch (check global + profile allowAsync, cap asyncBudgetMs, transfer Permit & cascade cleanup to child virtual thread finally), GIT_WORKTREE / active TaskWorkspace allocation, parent->child CancellationToken cascade

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V28__delegation_cross_agent_and_sandbox.sql      # NEW (adds ONLY delegation_chain_json + execution_backend + idx_work_orders_target_profile)
│   └── postgresql/V28__delegation_cross_agent_and_sandbox.sql  # NEW
└── java/com/qualityos/storage/
    └── WorkOrderEntity.java / JpaWorkOrderStore.java           # MODIFY: map delegation_chain_json & execution_backend (reusing V12 target_profile_name)

qualityos-web/src/main/java/com/qualityos/web/api/
├── TraceAuditView.java                       # MODIFY: add List<WorkOrderView> workOrders (keep 4-arg compat ctor)
├── WorkOrderView.java                        # MODIFY: expose delegationChain & executionBackend (alongside existing targetProfileName)
└── AuditQueryApiController.java              # MODIFY: inject optional WorkOrderStore (keep 3-arg compat ctor), filter workOrders via visible(principal, order.parentSessionId(), visibility)

qualityos-boot/src/main/
├── resources/application.yaml                # MODIFY: qualityos.sandbox.shell.* (bracketed env-networks key "[order:fat]") & qualityos.delegation.*
└── java/com/qualityos/boot/tool/ToolConfiguration.java # MODIFY: register ContainerSandboxProperties & CommandExecutionBackend bean (fail-closed)
```

## Ordinary-Model Execution Guardrails

1. **Deterministic container naming & 039 drain reuse**: Design `CommandExecutionBackend` to return `LaunchedCommand(Process, AutoCloseable cleanup)` so `ShellTools` reuses 100% of 039 `drain` + 045 `StreamingOutputPump` + `ShellTools.CommandResult` without duplication. Assign `--name qos-run-<shortHex>` before `docker run`; `cleanup.close()` invokes `docker kill <name>` then `docker rm -f <name>` on timeout, interrupt, or cancellation.
2. **Testability & Hardening of `DockerSandboxBackend`**: Inject a `ShellProcessLauncher` seam so `TC-Q06-01`/`02` run without Docker. Fail closed (`WORKDIR_OUTSIDE_TASK_WORKSPACE`) when `TaskWorkspaceContext.current() == null`, resolve canonical paths with `Path.toRealPath()`, explicitly reject `/`, `/var/run/docker.sock`, `/etc`, `/proc`, `/sys`, reject image names starting with `-` or outside `^[a-zA-Z0-9][a-zA-Z0-9._:/@-]{0,255}$`, and validate `envNetworks` values against `^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$`.
3. **Bytecode Guard (`ToolSandboxWiringTest`)**: Keep `sandbox.enforce(...)` as the VERY FIRST bytecode call inside `ShellTools.shell(String, List<String>)` before invoking `CommandExecutionBackend`, and update `ToolSandboxWiringTest.EXEMPTIONS` for the updated `DelegationTools.delegateTask(...)` method signature.
4. **Preserve 023 & Compat Constructors**: Preserve 023 same-Agent depth-1 `A -> A` delegation (cycle check triggers when `!target.equals(parent) && chain.contains(target)`), keep 5-arg `Profile.DelegationConfig`, 29/30-arg `WorkOrder`, 4-arg `TraceAuditView`, and 3-arg `AuditQueryApiController` constructors.
5. **Verification**: `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.

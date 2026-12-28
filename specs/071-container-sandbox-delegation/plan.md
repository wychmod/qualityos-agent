# Implementation Plan: Container Execution Sandbox & Controlled Cross-Agent Delegation (PRD-Q06)

**Branch**: `071-container-sandbox-delegation` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

1. Introduce `CommandExecutionBackend` SPI in `qualityos-tool/builtin/` bridging cleanly to existing `ShellProcessLauncher` / `ShellTools` (preserving 039 `ShellExecutionResult` & `StreamingOutputPump` unchanged). Implement `LocalProcessBackend` (existing behavior), hardened `DockerSandboxBackend` (strict argv array, fail-closed without host fallback, guaranteed `docker kill` + `docker rm -f`), and `KubernetesPodBackend` SPI stub/properties.
2. Extend `qualityos-core/delegation/` (`DelegationPolicy`, `DefaultDelegationServiceImpl`, `DelegationRejectionReason`, `WorkOrder`) and Flyway **V28** (`V28__delegation_cross_agent_and_sandbox.sql`) to support `allowed_delegates` in `AGENT.md`, 3-way tool intersection, `delegation_chain` cycle detection, `maxDepth <= 2`, `WRITE_REQUIRES_TASK_WORKSPACE`, async cross-Agent work orders, and parent-to-child cancellation cascade.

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
├── CommandExecutionBackend.java              # NEW SPI (execute + backendName)
├── ContainerSandboxProperties.java           # NEW config: backend(local|docker|k8s), imageAllowlist, cpus, memory, pidsLimit, user, tmpfsSize, envNetworks
├── ContainerSandboxException.java            # NEW errorCode: SANDBOX_BACKEND_UNAVAILABLE | IMAGE_NOT_ALLOWED | WORKDIR_OUTSIDE_TASK_WORKSPACE
├── LocalProcessBackend.java                  # NEW wraps existing ProcessBuilderShellLauncher
├── DockerSandboxBackend.java                 # NEW hardened docker run argv builder + bounded output pump + forced docker kill/rm -f
├── KubernetesPodBackend.java                 # NEW SPI interface/placeholder throwing SANDBOX_BACKEND_UNAVAILABLE until K8s adapter configured
└── ShellTools.java                           # MODIFY: delegate execution to CommandExecutionBackend while keeping 039 result contract

qualityos-core/src/main/java/com/qualityos/core/
├── profile/Profile.java                      # MODIFY: add List<String> allowedDelegates, int maxDelegationDepth (default 1)
├── agent/AgentLoader.java                    # MODIFY: parse frontmatter allowed_delegates & max_delegation_depth (cap 2)
└── delegation/
    ├── DelegationRejectionReason.java        # MODIFY: add DELEGATION_CYCLE_DETECTED, DELEGATION_DEPTH_EXCEEDED, TARGET_AGENT_NOT_ALLOWED, WRITE_REQUIRES_TASK_WORKSPACE
    ├── DelegationPolicy.java                 # MODIFY: 3-way intersection (callerGrant ∩ targetAgentTools ∩ delegationAllowlist), cycle & depth checks
    ├── WorkOrder.java                        # MODIFY: add targetAgent, delegationChain (JSON/list)
    └── DefaultDelegationServiceImpl.java     # MODIFY: support cross-Agent + async work orders + parent->child CancellationToken cascade

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V28__delegation_cross_agent_and_sandbox.sql      # NEW
│   └── postgresql/V28__delegation_cross_agent_and_sandbox.sql  # NEW
└── java/com/qualityos/storage/
    ├── WorkOrderEntity.java / JpaWorkOrderStore.java           # MODIFY: map target_agent, delegation_chain_json

qualityos-boot/src/main/resources/application.yaml              # MODIFY: qualityos.sandbox.shell.* & qualityos.delegation.*
```

## Ordinary-Model Execution Guardrails

1. **Deterministic container naming for guaranteed cleanup**: Assign every container a unique name `--name qos-run-<shortHex>` before invoking `docker run`; in `finally` (on timeout, interrupt, or cancellation), invoke `docker kill <name>` then `docker rm -f <name>` using separate short-timeout `ProcessBuilder` calls (never leaking containers even if `docker run` CLI process is killed).
2. **Testability of `DockerSandboxBackend` without Docker daemon**: Inject a `ShellProcessLauncher` (or command runner) seam into `DockerSandboxBackend` so `TC-Q06-01` and `TC-Q06-02` run deterministically on every dev machine and CI OS, while `TC-Q06-03` tests the real Docker daemon when available.
3. **SpotBugs `COMMAND_INJECTION` awareness**: Pass fixed `"docker"` executable and validated arguments in `List<String>` via `ProcessBuilder`; reject image names containing whitespace or characters outside `^[a-zA-Z0-9._:/@-]{1,256}$`.
4. **Verification**: `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.

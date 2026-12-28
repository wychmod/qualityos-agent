# Implementation Plan: Deterministic QA Workflow Orchestration Engine (PRD-Q07)

**Branch**: `072-deterministic-qa-workflow` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

Add the 12th Maven module **`qualityos-workflow`** adhering strictly to dependency inversion (contracts/ports in `qualityos-core/workflow`, engine/validator/6 YAML templates including zero-clone MCP `PR-CaseGen` in `qualityos-workflow`, JPA persistence & Flyway **V30** in `qualityos-storage`, REST + Vue read-only page in `qualityos-web`, `qos-agent workflow run` in `qualityos-cli`, auto-configuration in `qualityos-boot`).

## Technical Context

- **Language/Version**: JDK 21 GA APIs ONLY (`Executors.newVirtualThreadPerTaskExecutor()` + `Semaphore(maxParallelBranches)` + `RuntimeContextSnapshot.capture().wrapCallable(...)` — **NEVER use JDK 21 preview `StructuredTaskScope`**!)
- **Primary Dependencies**: Spring Boot 3.5.16, managed `jackson-dataformat-yaml` (omit `<version>` in `qualityos-workflow/pom.xml`, configure SnakeYAML `LoaderOptions` anti-bomb limits), `spotbugs-annotations` (`provided`), `slf4j-api`, Flyway V30, Vue 3 + Vite — **ZERO unvetted dependencies**
- **Storage**: SQLite & PostgreSQL (`V30__qa_workflows.sql`, PostgreSQL `Instant` columns MUST use **`TIMESTAMPTZ`**)
- **Testing**: JUnit 5, ArchUnit (`ArchitectureTest`: update `NON_CORE_MODULES` & `MODULE_PACKAGES`), MockMvc, headless CLI (`WorkflowRunner` test seam); `mvn -B clean verify`
- **Constraints**:
  - `qualityos-core` MUST NOT depend on `qualityos-workflow` (enforced via `ArchitectureTest` `NON_CORE_MODULES` + `MODULE_PACKAGES`)
  - `DETERMINISTIC_TOOL_NODE` & `CONDITION_GATE_NODE` MUST invoke `ToolExecutor.execute("wf:" + workflowRunId, call)` (with `ProfileContext` cleared while preserving `ProjectContext`/`TraceContext`/`PrincipalContext`/`TaskWorkspaceContext`) / JSON evaluator directly (`0` `ProviderService` calls)
  - `PARALLEL_BRANCH_NODE` MUST use `Executors.newVirtualThreadPerTaskExecutor()` (`@SuppressWarnings("PMD.ThreadPoolCreationRule")`) + `Semaphore(maxParallelBranches)` + `RuntimeContextSnapshot.capture().wrapCallable(...)`
  - Zero `synchronized` around node/tool/DB execution
  - All REST endpoints enforce `AccessAuthorizer.requireAuthenticated`, `ProjectScopeRequestSupport.reconcile`, `DefaultAccessAuthorizer.matchesProjectScope` (`403`), `WebhookUrlValidator` (`403`), and `@SuppressFBWarnings("SPRING_ENDPOINT")`

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–IV. JDK 21 / ReAct / Spring AI / Provider | PASS | ReAct remains inside `AGENT_NODE`; StateGraph orchestrates outside ReAct |
| V–VII. Tool / Audit / Sandbox | PASS | Deterministic tool nodes still execute through `ToolExecutor` + `Sandbox` + `tool_invocations` audit |
| VIII. Dependency inversion | PASS | New module `qualityos-workflow` depends on `qualityos-core/workflow` ports only |
| IX. Demonstrable stories | PASS | `TC-Q07-01`..`06` validate every node type, rollback, resume, budget, and CLI |

## Project Structure

```text
pom.xml                                                                  # MODIFY: add <module>qualityos-workflow</module> AND <dependencyManagement> entry
qualityos-core/src/main/java/com/qualityos/core/workflow/
├── WorkflowNodeType.java                                                # NEW AGENT_NODE, DETERMINISTIC_TOOL_NODE, CONDITION_GATE_NODE, PARALLEL_BRANCH_NODE
├── WorkflowStatus.java                                                  # NEW PENDING, RUNNING, SUCCEEDED, FAILED, CANCELLED, BUDGET_EXCEEDED
├── WorkflowNodeStatus.java                                              # NEW PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED, CANCELLED
├── WorkflowDefinition.java / WorkflowNodeSpec.java / WorkflowEdgeSpec.java / RetryLoopEdgeSpec.java / WorkflowBudget.java
├── WorkflowRun.java / WorkflowNodeExecution.java
├── WorkflowStore.java                                                   # NEW SPI
├── WorkflowEngine.java                                                  # NEW port (start, resume, cancel, getRun, listRuns)
└── WorkflowValidationException.java                                     # NEW -> HTTP 400

qualityos-workflow/                                                      # NEW MAVEN MODULE
├── pom.xml                                                              # depends on qualityos-core + managed jackson-dataformat-yaml (no <version>) + slf4j-api + spotbugs-annotations (provided)
└── src/main/
    ├── resources/workflows/builtin/
    │   ├── PR-CaseGen.yaml                                              # NEW zero-clone MCP testcase gen (git.* diff -> search_qa_knowledge -> case.* dedupe -> qa.test_cases.v1 -> case.* draft)
    │   ├── PR-TestGen.yaml                                              # NEW containerized automated test code gen (shell toolArgs: { executable, arguments })
    │   ├── UI-Explore-Gen.yaml                                          # NEW
    │   ├── CI-Failure-Triage.yaml                                       # NEW
    │   ├── Auto-Heal.yaml                                               # NEW
    │   └── Release-Risk-Gate.yaml                                       # NEW
    └── java/com/qualityos/workflow/
        ├── WorkflowGraphValidator.java                                  # NEW DFS cycle check, retry cap <=5, dual mode (checkAgentExists=false for builtin startup, true for custom API & run start)
        ├── ConditionExpressionEvaluator.java                            # NEW safe JSON path equality/comparison evaluator (no SpEL/JS eval!)
        ├── BuiltinWorkflowCatalog.java                                  # NEW loads 6 YAML templates with strict YAML LoaderOptions anti-bomb limits
        ├── DefaultWorkflowEngine.java                                   # NEW StateGraph executor (AST TextNode substitution, captureFailureAsOutput, FileRollbackService reverse rollback, budget guard, resume-safe Q05 webhook)
        └── package-info.java

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V30__qa_workflows.sql                                     # NEW
│   └── postgresql/V30__qa_workflows.sql                                 # NEW (TIMESTAMPTZ for all Instant cols!)
└── java/com/qualityos/storage/workflow/
    ├── WorkflowDefinitionEntity.java / WorkflowDefinitionRepository.java
    ├── WorkflowRunEntity.java / WorkflowRunRepository.java
    ├── WorkflowNodeExecutionEntity.java / WorkflowNodeExecutionRepository.java
    └── JpaWorkflowStore.java

qualityos-web/src/main/
├── java/com/qualityos/web/api/WorkflowApiController.java                # NEW REST endpoints (+ GET /api/v1/workflow-runs list, AccessAuthorizer, ProjectScopeRequestSupport, matchesProjectScope, WebhookUrlValidator, @SuppressFBWarnings("SPRING_ENDPOINT"))
└── frontend/src/
    ├── api/workflows.ts                                                 # NEW
    ├── pages/WorkflowsPage.vue                                          # NEW read-only workflow run/node viewer (ZERO v-html)
    └── router/index.ts & components/AdminLayout.vue                     # MODIFY: register /workflows route & aligned AppIcon IconName

qualityos-cli/src/main/java/com/qualityos/cli/
├── command/WorkflowCommand.java                                         # NEW `qos-agent workflow run` + WorkflowExitCode + Stage-A --project/--env + WorkflowRunner seam
└── QualityOsCli.java                                                    # MODIFY: register WorkflowCommand subcommand (exact path: com/qualityos/cli/QualityOsCli.java)

qualityos-boot/
├── pom.xml                                                              # MODIFY: depend on qualityos-workflow
├── src/main/java/com/qualityos/boot/workflow/WorkflowConfiguration.java # NEW Spring wiring
└── src/test/java/com/qualityos/arch/ArchitectureTest.java               # MODIFY: register qualityos-workflow in NON_CORE_MODULES & MODULE_PACKAGES
```

## Ordinary-Model Execution Guardrails

1. **NO SpEL / ScriptEngine / JDK Preview `StructuredTaskScope`**: Implement `ConditionExpressionEvaluator` as a safe Jackson `JsonNode` comparator; implement `PARALLEL_BRANCH_NODE` using standard JDK 21 `Executors.newVirtualThreadPerTaskExecutor()` (`@SuppressWarnings("PMD.ThreadPoolCreationRule")`) + `Semaphore(maxParallelBranches)` + `RuntimeContextSnapshot.capture().wrapCallable(...)`.
2. **AST Substitution & Shell Non-Zero Exit Parsing**: Perform `{{...}}` template variable replacement at the Jackson `TextNode` AST level (never raw JSON string concatenation, preventing JSON injection). In `DETERMINISTIC_TOOL_NODE`, support `captureFailureAsOutput: true` (default true for `shell` connected to condition/retry) parsing the JSON payload after the first `\n` of `ToolFailureException`/`ToolResult.errorMessage()` into `outputJson`, and invoke `ToolExecutor.execute("wf:" + workflowRunId, call)` with `ProfileContext` cleared.
3. **Auto-Heal Worktree Rollback (Real 025 `FileRollbackService`)**: When a retry loop exhausts `maxAttempts` with `rollbackWorkspaceOnExhaust: true`, call `FileRollbackService.rollback(childRunId, List.of(), triggeringPrincipal)` in **strict reverse execution order** across all `AGENT_NODE` `childRunId`s executed inside the heal scope (using the authenticated/local triggering `Principal` captured via `RuntimeContextSnapshot`).
4. **Two-Mode Validation & Module Registration**: Built-in templates validate structure at startup with `checkAgentExists=false` (supporting `vars.agentOverrides` and validating against `ProfileRegistry` at run start); `POST /api/v1/workflows` validates with `checkAgentExists=true`. Register `qualityos-workflow` in root `pom.xml` `<modules>` & `<dependencyManagement>`, `qualityos-boot/pom.xml`, and `ArchitectureTest` (`NON_CORE_MODULES` + `MODULE_PACKAGES`).
5. **Resume-Safe Webhook Key**: When a workflow finishes after `/resume` with `callbackUrl` set, key the Q05 outbox delivery with `workflowRunId + ":r" + resumeCount` (or `insertIfAbsent`) so it never violates `run_webhook_deliveries.run_id UNIQUE`.
6. **Frontend & Full Gate**: Align `AdminLayout.vue` nav `icon` with `AppIcon.vue` `IconName`, rebuild `npm ci && npm run build` in `qualityos-web/src/main/frontend`, then `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations (`qualityos-workflow` follows Principle VIII modular extension).

# Implementation Plan: Deterministic QA Workflow Orchestration Engine (PRD-Q07)

**Branch**: `072-deterministic-qa-workflow` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

Add the 12th Maven module **`qualityos-workflow`** adhering strictly to dependency inversion (contracts/ports in `qualityos-core/workflow`, engine/validator/5 YAML templates in `qualityos-workflow`, JPA persistence & Flyway **V29** in `qualityos-storage`, REST + Vue read-only page in `qualityos-web`, `qos-agent workflow run` in `qualityos-cli`, auto-configuration in `qualityos-boot`).

## Technical Context

- **Language/Version**: JDK 21 (Virtual Threads, `StructuredTaskScope` or bounded `ExecutorService` wrapped with `RuntimeContextSnapshot`)
- **Primary Dependencies**: Spring Boot 3.5.16, Jackson YAML/JSON, SnakeYAML (already managed), Flyway V29, Vue 3 + Vite — **ZERO unvetted dependencies**
- **Storage**: SQLite & PostgreSQL (`V29__qa_workflows.sql`)
- **Testing**: JUnit 5, ArchUnit (`ArchitectureTest`), MockMvc, headless CLI; `mvn -B clean verify`
- **Constraints**:
  - `qualityos-core` MUST NOT depend on `qualityos-workflow` (add explicit ArchUnit assertion)
  - `DETERMINISTIC_TOOL_NODE` & `CONDITION_GATE_NODE` MUST invoke `ToolExecutor` / JSON evaluator directly (`0` `ProviderService` calls)
  - `PARALLEL_BRANCH_NODE` MUST wrap every branch task via `RuntimeContextSnapshot.capture().wrapCallable(...)`
  - Zero `synchronized` around node/tool/DB execution

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–IV. JDK 21 / ReAct / Spring AI / Provider | PASS | ReAct remains inside `AGENT_NODE`; StateGraph orchestrates outside ReAct |
| V–VII. Tool / Audit / Sandbox | PASS | Deterministic tool nodes still execute through `ToolExecutor` + `Sandbox` + `tool_invocations` audit |
| VIII. Dependency inversion | PASS | New module `qualityos-workflow` depends on `qualityos-core/workflow` ports only |
| IX. Demonstrable stories | PASS | `TC-Q07-01`..`06` validate every node type, rollback, resume, budget, and CLI |

## Project Structure

```text
pom.xml                                                                  # MODIFY: add <module>qualityos-workflow</module>
qualityos-core/src/main/java/com/qualityos/core/workflow/
├── WorkflowNodeType.java                                                # NEW AGENT_NODE, DETERMINISTIC_TOOL_NODE, CONDITION_GATE_NODE, PARALLEL_BRANCH_NODE
├── WorkflowStatus.java                                                  # NEW PENDING, RUNNING, SUCCEEDED, FAILED, CANCELLED, BUDGET_EXCEEDED
├── WorkflowNodeStatus.java                                              # NEW PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED, CANCELLED
├── WorkflowDefinition.java / WorkflowNodeSpec.java / WorkflowEdgeSpec.java / RetryLoopEdgeSpec.java / WorkflowBudget.java
├── WorkflowRun.java / WorkflowNodeExecution.java
├── WorkflowStore.java                                                   # NEW SPI
├── WorkflowEngine.java                                                  # NEW port (start, resume, cancel, getRun)
└── WorkflowValidationException.java                                     # NEW -> HTTP 400

qualityos-workflow/                                                      # NEW MAVEN MODULE
├── pom.xml                                                              # depends on qualityos-core + jackson-dataformat-yaml
└── src/main/
    ├── resources/workflows/builtin/
    │   ├── PR-TestGen.yaml                                              # NEW
    │   ├── UI-Explore-Gen.yaml                                          # NEW
    │   ├── CI-Failure-Triage.yaml                                       # NEW
    │   ├── Auto-Heal.yaml                                               # NEW
    │   └── Release-Risk-Gate.yaml                                       # NEW
    └── java/com/qualityos/workflow/
        ├── WorkflowGraphValidator.java                                  # NEW DFS cycle check, retry cap <=5, ref checks
        ├── ConditionExpressionEvaluator.java                            # NEW safe JSON path equality/comparison evaluator (no SpEL/JS eval!)
        ├── BuiltinWorkflowCatalog.java                                  # NEW loads 5 YAML templates from classpath
        ├── DefaultWorkflowEngine.java                                   # NEW StateGraph executor + budget guard + resume + rollback + Q05 webhook
        └── package-info.java

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V29__qa_workflows.sql                                     # NEW
│   └── postgresql/V29__qa_workflows.sql                                 # NEW
└── java/com/qualityos/storage/workflow/
    ├── WorkflowDefinitionEntity.java / WorkflowDefinitionRepository.java
    ├── WorkflowRunEntity.java / WorkflowRunRepository.java
    ├── WorkflowNodeExecutionEntity.java / WorkflowNodeExecutionRepository.java
    └── JpaWorkflowStore.java

qualityos-web/src/main/
├── java/com/qualityos/web/api/WorkflowApiController.java                # NEW REST endpoints
└── frontend/src/
    ├── api/workflows.ts                                                 # NEW
    ├── pages/WorkflowsPage.vue                                          # NEW read-only workflow run/node viewer (ZERO v-html)
    └── router/index.ts & AdminLayout.vue                                # MODIFY: register /workflows route

qualityos-cli/src/main/java/com/qualityos/cli/command/
├── WorkflowCommand.java                                                 # NEW `qos-agent workflow run <name> --vars <json> --output json`
└── QualityOsCli.java                                                    # MODIFY: register WorkflowCommand subcommand

qualityos-boot/
├── pom.xml                                                              # MODIFY: depend on qualityos-workflow
├── src/main/java/com/qualityos/boot/workflow/WorkflowConfiguration.java # NEW Spring wiring
└── src/test/java/com/qualityos/arch/ArchitectureTest.java               # MODIFY: enforce core !-> workflow rule
```

## Ordinary-Model Execution Guardrails

1. **NO SpEL / ScriptEngine / Nashorn in `ConditionExpressionEvaluator`**: Implement a tiny, safe, deterministic JSON-pointer predicate parser supporting `==`, `!=`, `>`, `>=`, `<`, `<=`, `&&`, `||` over `JsonNode` (e.g. `$.exitCode == 0`, `$.category == "TEST_SCRIPT_DRIFT"`). Zero code-injection surface, passes FindSecBugs cleanly!
2. **Graph validation algorithm**: Remove declared `RetryLoopEdge`s (each validated `1 <= maxAttempts <= 5` and pointing to an ancestor/valid target) BEFORE running Kahn's/DFS topological cycle check on regular edges — any remaining cycle is an illegal implicit cycle -> reject `400`.
3. **Auto-Heal Worktree Rollback**: Before entering a heal loop (or before `Generator`/`Healer` mutates files), record the 025 `TaskWorkspace` baseline snapshot; if retry loop finishes without turning green, invoke the existing 025 rollback/restore service and verify files revert to original SHA-256.
4. **Module registration**: Add `qualityos-workflow` to parent `pom.xml` `<modules>` AND `<dependencyManagement>`, plus `qualityos-boot/pom.xml`, and include `package-info.java` so Checkstyle/SpotBugs pass.
5. **Frontend & Full Gate**: `npm ci && npm run build` in `qualityos-web/src/main/frontend`, then `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations (`qualityos-workflow` follows Principle VIII modular extension).

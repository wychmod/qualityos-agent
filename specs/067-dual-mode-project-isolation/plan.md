# Implementation Plan: Dual-Mode Execution (`qa / general`) & Project/Environment Isolation (PRD-Q02)

**Branch**: `067-dual-mode-project-isolation` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `specs/067-dual-mode-project-isolation/spec.md`

## Summary

Introduce two orthogonal isolation mechanisms into the existing 11-module `qualityos-agent` runtime:
1. **`AgentMode` (`QA` / `GENERAL`)** on `Profile` and `AGENT.md`, hard-gating implicit long-term memory recall (`PromptBuilder`), memory tools (`EffectiveToolScope` / `ToolExecutor`), and post-run async memory candidate extraction when `mode == QA` and `allowMemoryInQa == false`.
2. **`ProjectContext(projectId, env)`** propagated as the **7th ThreadLocal in `RuntimeContextSnapshot`** (plus MDC `projectId` and `env` whitelisted in `logback-spring.xml`), persisted via dual-track Flyway **V25** across `sessions`, `runs`, `llm_calls`, `tool_invocations`, `sandbox_whitelist`, and `mcp_server_configs`, and enforced fail-closed across `WhitelistSandbox`, `McpServerRegistry`, `AuthenticationFilter` / `AccessAuthorizer`, `RunCommand` CLI, and Vue 3 `/admin/`.

## Technical Context

- **Language/Version**: JDK 21 (strictly Java 21; no preview features)
- **Primary Dependencies**: Spring Boot 3.5.16, Spring Data JPA, Flyway (dual-track `sqlite` & `postgresql`), Picocli 4.7.7, Logstash Logback Encoder 9.0, Vue 3 + TypeScript + Vite
- **Storage**: SQLite (default `.qualityos/qualityos.db`) & PostgreSQL; Flyway `V25__project_env_isolation.sql`
- **Testing**: JUnit 5, Spring Boot Test, MockMvc, ArchUnit 1.4.1; `mvn -B clean verify` (Spotless, Checkstyle, PMD/P3C, SpotBugs+FindSecBugs)
- **Target Platform**: Single-node JVM fat JAR (`qualityos-boot-0.2.0.jar`), Linux/Windows/macOS
- **Project Type**: Multi-module Maven monolith + embedded Vue 3 SPA (`qualityos-web/src/main/frontend`)
- **Performance Goals**: Zero additional DB round-trips per tool call for `ProjectContext` (in-memory ThreadLocal snapshot); sandbox rule lookup remains O(N) in-memory cache
- **Constraints**:
  - Zero `synchronized` around blocking I/O (use `ReentrantLock`)
  - Single `TaskDecorator` in container (`ObservabilityConfig`); zero `InheritableThreadLocal`
  - Literal `value.replaceAll("[\r\n]", "_")` before logging user-controlled strings (FindSecBugs)
  - Avoid `String.toLowerCase(Locale.ROOT)` where SpotBugs `IMPROPER_UNICODE` triggers — use explicit ASCII lowercase helper when normalizing ASCII identifiers/enums
  - `qualityos-core` MUST NOT depend on outer modules

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I. JDK 21 + Spring Boot 3.x monolith | PASS | No new services or external middleware |
| II. Self-implemented ReAct loop | PASS | `ReActLoop` & `PromptBuilder` modified directly in `qualityos-core` |
| III. Spring AI half-only (no auto tool exec) | PASS | Untouched; tool authorization enforced in `ToolExecutor` |
| IV. Explicit Provider mapping | PASS | Untouched |
| V. Single `qualityos-tool` module | PASS | Sandbox & MCP scoping changes stay inside `qualityos-tool` |
| VI. Audit day one in DB | PASS | `llm_calls` & `tool_invocations` gain `project_id` and `env` columns in V25 |
| VII. Sandbox interface first | PASS | `WhitelistSandbox` and `WhitelistPolicy` extended with `(projectId, env)` scope |
| VIII. Dependency inversion | PASS | `AgentMode`, `ProjectContext`, `ProjectContextHolder` live in `qualityos-core` |
| IX. Independently demonstrable stories | PASS | Each US1–US4 has dedicated automated tests (`TC-Q02-01`..`06`) |

## Project Structure

### Documentation (this feature)

```text
specs/067-dual-mode-project-isolation/
├── spec.md
├── checklists/requirements.md
├── plan.md
├── research.md
├── data-model.md
├── contracts/project-isolation-api.md
├── quickstart.md
└── tasks.md
```

### Source Code (exact repository paths to create or modify)

```text
qualityos-core/src/main/java/com/qualityos/core/
├── profile/
│   ├── AgentMode.java                        # NEW enum QA, GENERAL
│   └── Profile.java                          # MODIFY: add AgentMode mode, boolean allowMemoryInQa (back-compat ctor)
├── project/
│   ├── ProjectContext.java                   # NEW record(projectId, env) + regex validation + DEFAULT/GLOBAL helpers
│   ├── ProjectContextHolder.java             # NEW ThreadLocal holder with AutoCloseable Scope
│   └── ProjectScopeViolationException.java   # NEW unchecked exception -> HTTP 400/403
├── agent/
│   └── AgentLoader.java                      # MODIFY: parse frontmatter mode & allow_memory_in_qa (fail-fast invalid enum)
├── prompt/
│   └── PromptBuilder.java                    # MODIFY: skip long-term memory recall when profile.isQaMemoryRestricted()
├── run/
│   ├── RuntimeContextSnapshot.java           # MODIFY: add 7th field ProjectContext (keep 5/6-arg back-compat ctors!)
│   ├── RunRecord.java                        # MODIFY: add projectId, env
│   └── SingleRunRequest.java / SingleRunOutput.java  # MODIFY: carry projectId, env
├── tool/
│   ├── EffectiveToolScope.java               # MODIFY: strip save_memory/search_memory in QA mode
│   └── ToolExecutor.java                     # MODIFY: enforce QA memory tool denial + record projectId/env in audit
├── memory/
│   └── (memory extraction hook/listener)     # MODIFY: skip extraction when profile.isQaMemoryRestricted()
├── sandbox/
│   └── WhitelistEntry.java / WhitelistCommand.java # MODIFY: add projectId, env (default "*")
├── mcp/
│   └── McpServerDefinition.java              # MODIFY: add projectId, env (default "*")
├── security/
│   ├── Principal.java                        # MODIFY: add Set<String> allowedProjects, Set<String> allowedEnvs
│   └── DefaultAccessAuthorizer.java          # MODIFY: add checkProjectAccess(Principal, ProjectContext)
└── trace/
    └── TraceContext.java                     # MODIFY: add MDC keys PROJECT_ID="projectId", ENV="env"

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V25__project_env_isolation.sql      # NEW
│   └── postgresql/V25__project_env_isolation.sql  # NEW
└── java/com/qualityos/storage/
    ├── SessionEntity.java / JpaSessionManager.java       # MODIFY: project_id, env + project filter
    ├── RunEntity.java / JpaRunStore.java                 # MODIFY: project_id, env
    ├── LlmCall.java / JpaLlmCallAuditor.java             # MODIFY: project_id, env
    ├── ToolInvocation.java / JpaToolInvocationAuditor.java # MODIFY: project_id, env
    ├── JpaRunAuditReader.java / JpaSessionAuditReader.java # MODIFY: filter by allowedProjects/Envs
    ├── sandbox/SandboxWhitelistEntryEntity.java / JpaSandboxWhitelistStore.java # MODIFY
    └── mcp/McpServerConfigEntity.java / JpaMcpServerConfigStore.java            # MODIFY

qualityos-tool/src/main/java/com/qualityos/tool/
├── sandbox/WhitelistPolicy.java / WhitelistSandbox.java  # MODIFY: match (projectId, env) + global baseline ("*","*")
└── mcp/McpClientService.java                             # MODIFY: filter visible MCP tools by ProjectContextHolder.current()

qualityos-web/src/main/
├── java/com/qualityos/web/
│   ├── security/SecurityProperties.java / WebAuthenticationResolver.java / AuthenticationFilter.java
│   ├── project/ProjectContextFilter.java                 # NEW OncePerRequestFilter parsing X-Project-Id / X-Env
│   ├── api/RunApiController.java / SessionApiController.java / AuditApiController.java
│   ├── sandbox/SandboxWhitelistController.java
│   ├── api/McpServerAdminApiController.java
│   └── GlobalExceptionHandler.java                       # MODIFY: map ProjectScopeViolationException -> 400/403
└── frontend/src/
    ├── api/client.ts                                     # MODIFY: send X-Project-Id & X-Env from localStorage
    ├── components/AdminLayout.vue                        # MODIFY: top-bar Project / Env switcher
    └── i18n/messages/{en,zh}.ts                          # MODIFY: labels

qualityos-cli/src/main/java/com/qualityos/cli/command/
└── RunCommand.java                                       # MODIFY: --project, --env validated before Spring boot

qualityos-boot/src/main/resources/
├── logback-spring.xml                                    # MODIFY: add projectId & env to prod includeMdcKeyName
└── application.yaml                                      # MODIFY: qualityos.project.enforce-explicit=false default
```

## Ordinary-Model Execution Guardrails (MUST READ BEFORE CODING)

1. **Backward compatibility first**: Keep ALL existing constructors/factory methods on `Profile`, `RuntimeContextSnapshot`, `Principal`, `WhitelistEntry`, `McpServerDefinition` as delegating overloads defaulting to `GENERAL` / `default` / `local` / `*` so the 2,449 existing tests compile and pass without mass breakage.
2. **SQLite `ALTER TABLE` rules**: SQLite only supports one `ADD COLUMN` per `ALTER TABLE` statement; do NOT combine multiple columns in one `ALTER TABLE`. Provide `DEFAULT 'default'` / `DEFAULT 'local'` / `DEFAULT '*'` on `NOT NULL` columns so existing rows backfill automatically.
3. **Logback prod JSON whitelist**: Add `<includeMdcKeyName>projectId</includeMdcKeyName>` and `<includeMdcKeyName>env</includeMdcKeyName>` inside `<springProfile name="prod">` in `qualityos-boot/src/main/resources/logback-spring.xml`.
4. **SpotBugs / P3C hygiene**: Never use `toLowerCase(Locale.ROOT)` for ASCII enum parsing (use explicit char loop); always sanitize untrusted headers with `.replaceAll("[\r\n]", "_")` before logging; never use `synchronized` around DB/HTTP calls.
5. **Frontend build**: After editing `qualityos-web/src/main/frontend/**`, run `npm ci && npm run build` inside `qualityos-web/src/main/frontend` so `qualityos-web/src/main/resources/static/admin/**` is updated.
6. **Full verification**: Always run `mvn -B spotless:apply && mvn -B clean verify` from repo root (never single-module `-pl` without `-am`).

## Complexity Tracking

No Constitution violations.

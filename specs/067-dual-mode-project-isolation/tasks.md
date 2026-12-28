# Tasks: Dual-Mode Execution (`qa / general`) & Project/Environment Isolation (PRD-Q02)

**Input**: Design documents from `specs/067-dual-mode-project-isolation/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/project-isolation-api.md`

## Mandatory Execution Guardrails (Read Before Starting)
- **JDK 21 only**: No `synchronized` around DB/HTTP/file I/O (use `ReentrantLock`).
- **Single `TaskDecorator`**: Never register a second `TaskDecorator` bean; propagate via `RuntimeContextSnapshot`.
- **SpotBugs / P3C**: Never use `toLowerCase(Locale.ROOT)` for ASCII checks (use a char loop); sanitize user headers with literal `.replaceAll("[\r\n]", "_")` before logging.
- **Backward Compatibility**: Keep old constructor overloads on `Profile`, `RuntimeContextSnapshot`, `Principal`, `WhitelistEntry`, `McpServerDefinition`.
- **Verification**: Run `npm ci && npm run build` in `qualityos-web/src/main/frontend`, then `mvn -B spotless:apply && mvn -B clean verify` from repo root. Count tests from `TEST-*.xml` only.

---

## Phase 1: Foundational Domain & Database Schema (Blocking Prerequisites)

- [x] T001 [P] Create `AgentMode` enum (`QA`, `GENERAL`) with ASCII case-insensitive parser failing fast on unknown values in `qualityos-core/src/main/java/com/qualityos/core/profile/AgentMode.java`
- [x] T002 [P] Create `ProjectScopeViolationException` (carrying error code `INVALID_PROJECT_SCOPE` or `PROJECT_ACCESS_DENIED` and HTTP status 400/403) in `qualityos-core/src/main/java/com/qualityos/core/project/ProjectScopeViolationException.java`
- [x] T003 Create immutable `ProjectContext(String projectId, String env)` with strict regex `^[a-z0-9][a-z0-9_-]{0,63}$` validation, `DEFAULT` (`default`/`local`), and `WILDCARD` (`*`) constant in `qualityos-core/src/main/java/com/qualityos/core/project/ProjectContext.java`
- [x] T004 Create `ProjectContextHolder` (`ThreadLocal<ProjectContext>` with `current()`, `open(ProjectContext)` setting MDC `projectId`/`env` and returning `AutoCloseable Scope` restoring prior ThreadLocal and MDC) in `qualityos-core/src/main/java/com/qualityos/core/project/ProjectContextHolder.java`
- [x] T005 Update `TraceContext` MDC constants and `qualityos-boot/src/main/resources/logback-spring.xml` prod `LogstashEncoder` whitelist to include `projectId` and `env` in `qualityos-core/src/main/java/com/qualityos/core/trace/TraceContext.java` and `qualityos-boot/src/main/resources/logback-spring.xml`
- [x] T006 Update `RuntimeContextSnapshot` to capture, install, and restore `ProjectContext` as the 7th field while keeping 5-arg and 6-arg backward-compatible constructors in `qualityos-core/src/main/java/com/qualityos/core/run/RuntimeContextSnapshot.java`
- [x] T007 Inspect exact column names of `sessions`, `runs`, `llm_calls`, `tool_invocations`, `sandbox_whitelist`, and `mcp_server_configs` in `V1`–`V16`, then create dual-track Flyway migrations in `qualityos-storage/src/main/resources/db/migration/sqlite/V25__project_env_isolation.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V25__project_env_isolation.sql`
- [x] T008 [P] Add Flyway V25 migration verification test (verifying backfill defaults `default`/`local` and `*`/`*` plus indexes) in `qualityos-storage/src/test/java/com/qualityos/storage/MigrationV25ProjectIsolationTest.java`

**Checkpoint**: Core domain types, `RuntimeContextSnapshot`, MDC whitelist, and V25 dual-track migrations compile and pass.

---

## Phase 2: User Story 1 - QA Mode Zero Implicit Memory Pollution (Priority: P1) 🎯 MVP

**Goal**: `mode: qa` Agents never recall implicit long-term memory, cannot invoke memory tools, and never emit async memory candidates; `mode: general` remains unchanged.

**Independent Test**: `TC-Q02-01` passes.

- [x] T009 [US1] Extend `Profile` with `AgentMode mode` (default `GENERAL`), `boolean allowMemoryInQa` (default `false`), `isQaMemoryRestricted()`, and backward-compatible constructors in `qualityos-core/src/main/java/com/qualityos/core/profile/Profile.java`
- [x] T010 [US1] Update `AgentLoader` to parse `mode` and `allow_memory_in_qa` from `AGENT.md` frontmatter and fail fast on invalid `mode` values in `qualityos-core/src/main/java/com/qualityos/core/agent/AgentLoader.java`
- [x] T011 [US1] Update `PromptBuilder` to skip long-term memory recall injection whenever `profile.isQaMemoryRestricted()` is true in `qualityos-core/src/main/java/com/qualityos/core/prompt/PromptBuilder.java`
- [x] T012 [US1] Exclude `save_memory` / `recall_memory` / `search_memory` from QA tool catalog and return `[DENIED:QA_MODE_MEMORY_DENIED]` if invoked directly in `qualityos-core/src/main/java/com/qualityos/core/tool/ToolAuthorizationService.java`, `qualityos-tool/src/main/java/com/qualityos/tool/ToolRegistry.java`, `qualityos-core/src/main/java/com/qualityos/core/tool/ToolExecutor.java`, and `qualityos-memory/src/main/java/com/qualityos/memory/tool/MemoryTools.java`
- [x] T013 [US1] Short-circuit post-run async memory candidate extraction when `profile.isQaMemoryRestricted()` is true in `qualityos-memory` / `qualityos-core` memory extraction listener (locate existing candidate extractor class via `git grep MemoryCandidate`)
- [x] T014 [US1] Implement `TC-Q02-01` automated integration test verifying QA vs GENERAL recall, candidate extraction count = 0, `save_memory` denied, and invalid `mode` fail-fast in `qualityos-boot/src/test/java/com/qualityos/boot/project/QaModeMemoryIsolationTest.java`

**Checkpoint**: US1 independently verified (`TC-Q02-01` green).

---

## Phase 3: User Story 2 - End-to-End `ProjectContext` Propagation & Audit Tagging (Priority: P1)

**Goal**: Every session, run, LLM call, tool invocation, and prod JSON log line records the exact `(projectId, env)` across 20+ concurrent virtual threads and parallel tool batches.

**Independent Test**: `TC-Q02-02` + prod JSON MDC log test pass.

- [x] T015 [P] [US2] Add `projectId` and `env` fields (defaulting to `default`/`local`) to `RunRecord`, `Session`, `LlmCallAuditEntry`, `ToolInvocationAuditEntry` in `qualityos-core/src/main/java/com/qualityos/core/`
- [x] T016 [US2] Map `project_id` and `env` columns on JPA entities and stores (`SessionEntity`/`JpaSessionManager`, `RunEntity`/`JpaRunStore`, `LlmCall`/`JpaLlmCallAuditor`, `ToolInvocation`/`JpaToolInvocationAuditor`), reading from `ProjectContextHolder.current()` when absent in `qualityos-storage/src/main/java/com/qualityos/storage/`
- [x] T017 [US2] Implement `TC-Q02-02` concurrency test launching 20 virtual threads alternating `(proj-a, fat)` and `(proj-b, uat)` through real `ParallelToolDispatcher` + `JpaSessionManager` + `JpaRunStore` + `JpaLlmCallAuditor` + `JpaToolInvocationAuditor` asserting 100% accurate 4-table `project_id`/`env` and query/authorizer isolation in `qualityos-storage/src/test/java/com/qualityos/storage/ProjectContextPropagationTest.java` plus real `LogstashEncoder` JSON MDC log test in `qualityos-boot/src/test/java/com/qualityos/boot/observability/ProjectMdcLogbackWhitelistTest.java`

**Checkpoint**: US2 independently verified (`TC-Q02-02` green).

---

## Phase 4: User Story 3 - Fail-Closed Sandbox & MCP Isolation by `(projectId, env)` (Priority: P2)

**Goal**: Sandbox rules and MCP servers are strictly scoped by `(projectId, env)` with deny-all default on unmatched environments.

**Independent Test**: `TC-Q02-03` and `TC-Q02-04` pass.

- [x] T018 [P] [US3] Extend `WhitelistEntry`, `WhitelistCommand`, `SandboxWhitelistEntryEntity`, and `JpaSandboxWhitelistStore` with `projectId` and `env` (default `"*"`) in `qualityos-core/src/main/java/com/qualityos/core/sandbox/` and `qualityos-storage/src/main/java/com/qualityos/storage/sandbox/`
- [x] T019 [US3] Update `WhitelistPolicy` and `WhitelistSandbox` to match rules strictly by active `ProjectContextHolder.current()` `(projectId, env)` (plus global read-only baseline `('*', '*')`), preventing cross-env or cross-project rule leakage and failing closed on empty matches in `qualityos-tool/src/main/java/com/qualityos/tool/sandbox/WhitelistPolicy.java` and `qualityos-tool/src/main/java/com/qualityos/tool/sandbox/WhitelistSandbox.java`
- [x] T020 [P] [US3] Extend `McpServerDefinition`, `McpServerConfigEntity`, and `JpaMcpServerConfigStore` with `projectId` and `env` (default `"*"` = `SHARED`) in `qualityos-core/src/main/java/com/qualityos/core/mcp/` and `qualityos-storage/src/main/java/com/qualityos/storage/mcp/`
- [x] T021 [US3] Update `McpClientService` / `ToolCatalog` / `DiscoveryTools` to expose only MCP servers matching active `(projectId, env)` or `SHARED`, denying cross-project tool invocations in `qualityos-tool/src/main/java/com/qualityos/tool/mcp/McpClientService.java`
- [x] T022 [P] [US3] Implement `TC-Q02-03` sandbox environment isolation test (`(order, fat)` denied `uat.order.local`, unmatched env deny-all) in `qualityos-tool/src/test/java/com/qualityos/tool/sandbox/ProjectScopedSandboxTest.java`
- [x] T023 [P] [US3] Implement `TC-Q02-04` MCP visibility, `DiscoveryTools` & invocation isolation test (`(payment, fat)` MCP hidden & denied in `(order, fat)`) in `qualityos-tool/src/test/java/com/qualityos/tool/mcp/ProjectScopedMcpIsolationTest.java`

**Checkpoint**: US3 independently verified (`TC-Q02-03`, `TC-Q02-04` green).

---

## Phase 5: User Story 4 - Token Auth Gate, REST Filter, CLI Flags & Vue Console Switcher (Priority: P2)

**Goal**: Enforce `allowedProjects` / `allowedEnvs` at HTTP perimeter before LLM execution, expose `--project` / `--env` in CLI, and add Vue console Project/Env selector.

**Independent Test**: `TC-Q02-05` and `TC-Q02-06` pass; Vue build succeeds.

- [x] T024 [US4] Extend `Principal`, `DefaultAccessAuthorizer`, `SecurityProperties`, and `WebAuthenticationResolver` with `allowedProjects` and `allowedEnvs` allowlists (enforced mode empty set = deny-all; legacy omitted defaults to `["*"]` when `enforce-explicit=false`) in `qualityos-core/src/main/java/com/qualityos/core/security/` and `qualityos-web/src/main/java/com/qualityos/web/security/`
- [x] T025 [US4] Create `ProjectContextFilter` (`OncePerRequestFilter`) parsing `X-Project-Id` / `X-Env`, validating format, sanitizing raw headers with `.replaceAll("[\r\n]", "_")` before logging, enforcing `Principal.permitsProject` (returning 403 before controller/LLM), and scoping `ProjectContextHolder` in `qualityos-web/src/main/java/com/qualityos/web/project/ProjectContextFilter.java`
- [x] T026 [US4] Update `GlobalExceptionHandler`, `RunApiController`, `SessionApiController`, `AuditApiController`, `SandboxWhitelistController`, and `McpServerAdminApiController` to reject header/body scope mismatch (400), enforce project filtering on search/audit queries, and expose `projectId`/`env` in DTOs in `qualityos-web/src/main/java/com/qualityos/web/`
- [x] T027 [US4] Add `--project` and `--env` options to `RunCommand` with pre-Spring validation (invalid `../etc` exits non-zero before booting runtime) and emit `projectId`/`env` in `SingleRunOutput` in `qualityos-cli/src/main/java/com/qualityos/cli/command/RunCommand.java` and `qualityos-core/src/main/java/com/qualityos/core/run/SingleRunOutput.java`
- [x] T028 [US4] Add `qualityos.project.enforce-explicit: false` config property in `qualityos-boot/src/main/resources/application.yaml`
- [x] T029 [P] [US4] Add Project/Env switcher to `AdminLayout.vue`, attach `X-Project-Id`/`X-Env` headers in `client.ts`, add EN/ZH i18n labels, and run `npm ci && npm run build` inside `qualityos-web/src/main/frontend/`
- [x] T030 [P] [US4] Implement `TC-Q02-05` token project/env 403 perimeter test (verifying `llm_calls` delta = 0) in `qualityos-web/src/test/java/com/qualityos/web/security/ProjectAuthorizationGateTest.java`
- [x] T031 [P] [US4] Implement `TC-Q02-06` CLI `--project`/`--env` valid + invalid early-exit test in `qualityos-cli/src/test/java/com/qualityos/cli/command/RunCommandProjectScopeTest.java`

---

## Phase 6: Polish & Harness Sign-off (H1–H5)

- [x] T032 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures, 0 errors across all Surefire/Failsafe XML reports
- [x] T033 Write `specs/067-dual-mode-project-isolation/acceptance-report.md` with commit hash, exact `TEST-*.xml` totals, and `TC-Q02-01`..`06` verification matrix, and mark Q02 `[x]` in `docs/requirements/qualityos/README.md`

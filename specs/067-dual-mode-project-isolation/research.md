# Research & Technical Decisions: PRD-Q02 (`067-dual-mode-project-isolation`)

## R-01: Flyway Migration Version Alignment
- **Decision**: Use **V25** (`V25__project_env_isolation.sql`) in both `sqlite/` and `postgresql/` directories.
- **Rationale**: Upstream 063 consumed `V23__knowledge_base.sql` and Q01 (`066`) consumed `V24__drop_team_tasks_tables.sql`. Using V25 avoids version collisions.
- **Alternatives considered**: Keeping draft `V22` from early PRD text (rejected — `V22__run_checkpoints.sql` already exists).

## R-02: `ProjectContext` Cross-Thread Propagation Mechanism
- **Decision**: Add `ProjectContext projectContext` as the 7th component of `com.qualityos.core.run.RuntimeContextSnapshot`, backed by `ProjectContextHolder` (`ThreadLocal<ProjectContext>`) with an `AutoCloseable Scope` that restores the previous value in `close()` and writes/restores MDC keys `projectId` and `env`.
- **Rationale**: `RuntimeContextSnapshot` is already wired into the container's single `TaskDecorator` (`ObservabilityConfig`), `ParallelToolDispatcher` (021), `DefaultDelegationServiceImpl` (023), and async Hook executors (029). Extending it covers every cross-thread hop automatically without adding a second `TaskDecorator` or `InheritableThreadLocal`.
- **Alternatives considered**: Separate `TaskDecorator` (forbidden — `SimpleAsyncTaskExecutorBuilder.getIfUnique()` silently drops multiple decorators); `InheritableThreadLocal` (broken on pooled/carrier threads and MDC).

## R-03: Sandbox `(projectId, env)` Rule Matching Semantics
- **Decision**: Each `sandbox_whitelist` row has `(project_id, env)` defaulting to `('*', '*')`. During evaluation for active `(P, E)`:
  - A rule matches iff `(rule.projectId == P && rule.env == E)` OR `(rule.projectId == '*' && rule.env == '*')`.
  - Global baseline `('*', '*')` rules apply **only to read-only actions** (`FILE_READ`, `HTTP_GET` when read-only) or legacy `default/local` compatibility; for any non-local environment (`env != 'local'`), mutating rules (`FILE_WRITE`, `SHELL`, `HTTP_POST`, `NOTIFY`) MUST match explicit `(P, E)` — never bleed from `(P, fat)` into `(P, uat)` or from `(order, fat)` into `(payment, fat)`.
  - If zero matching rules exist for `(P, E)`, result is strictly **DENY** (fail-closed).
- **Rationale**: Prevents accidental writes to `uat` or `prod` while preserving zero-config backward compatibility for existing `default/local` tests.

## R-04: QA Mode Memory Restriction Strategy
- **Decision**: Add `Profile.isQaMemoryRestricted()` returning `mode == AgentMode.QA && !allowMemoryInQa`. Enforce in 3 independent defense-in-depth layers:
  1. `PromptBuilder`: skip long-term memory recall block.
  2. `EffectiveToolScope` & `ToolExecutor`: hide `save_memory` and `search_memory` from visible tools AND deny direct tool execution with `ToolDenialReason.POLICY_DENIED` (`[DENIED: memory tools disabled in QA mode]`).
  3. Post-run memory candidate extraction (`MemoryCandidateExtractor` / run completion listener): short-circuit immediately with 0 candidates created.
- **Rationale**: Defense-in-depth ensures even if a model hallucinates a `save_memory` tool call, `ToolExecutor` rejects and audits it cleanly.

## R-05: Token `allowedProjects` / `allowedEnvs` Backward Compatibility
- **Decision**: Extend `SecurityProperties.TokenEntry` and `Principal` with `Set<String> allowedProjects` and `Set<String> allowedEnvs`.
  - When `qualityos.project.enforce-explicit=false` (default single-node mode) and `allowedProjects`/`allowedEnvs` are omitted on a token, treat as `["*"]` so all existing v0.2.0 security tests pass unchanged.
  - When a token explicitly configures `allowedProjects` or `allowedEnvs` (or when `qualityos.project.enforce-explicit=true`), check `allowed.contains("*") || allowed.contains(target)`; empty list under enforced mode denies all (`403`).
- **Rationale**: Preserves 100% compatibility with existing 018/033 tests while strictly enforcing fail-closed project authorization whenever configured or enforced.

## R-06: CLI Early Format Validation (Stage A — Zero Spring Startup)
- **Decision**: Validate `--project` and `--env` inside `RunCommand.call()` using `ProjectContext.validateIdentifier(...)` before initializing `QualityOsRuntime` / Spring context, returning `SingleRunExitCode.INVALID_INPUT` (non-zero) with a clean error message on invalid values like `../etc`.
- **Rationale**: Satisfies `TC-Q02-06` and avoids slow Spring boot for malformed CLI flags.

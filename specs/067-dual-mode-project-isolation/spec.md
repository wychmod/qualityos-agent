# Feature Specification: Dual-Mode Execution (`qa / general`) and Project/Environment Isolation

**Feature Branch**: `067-dual-mode-project-isolation`

**Created**: 2026-12-28

**Status**: Ready for Implementation

**Input**: PRD-Q02 (`docs/requirements/qualityos/Q02-dual-mode-and-project-isolation.md`) — Establish two QA-grade isolation boundaries in `qualityos-agent`: (1) Agent execution mode separation (`QA` vs `GENERAL`) so QA Agents disable implicit long-term memory extraction, recall, and write tools by default; (2) Project & environment isolation (`ProjectContext(projectId, env)`) across threads, sandbox allowlists, MCP server visibility, audit/session data, token authorization, CLI, and Vue debug console.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - QA Mode Zero Implicit Memory Pollution (Priority: P1)

As a QA engineer running deterministic regression and defect-triage Agents, I want an Agent declared with `mode: qa` to never read implicit long-term memory or automatically extract/write memory candidates during or after runs, while `mode: general` Agents preserve existing conversational memory behavior.

**Why this priority**: Deterministic reproducibility is the foundational requirement of a QA Agent; without disabling implicit memory contamination, repeated regression runs become flaky.

**Independent Test**: Seed long-term memory entries and enable global async memory candidate extraction; run the same prompt under a `mode: qa` Agent and a `mode: general` Agent, verifying zero recall, zero candidate extraction, and `DENIED` on `save_memory` in `qa` mode while `general` mode continues working unchanged.

**Acceptance Scenarios**:

1. **Given** an Agent definition declares `mode: qa` and global memory candidate extraction is enabled with pre-existing long-term memories, **When** a run executes, **Then** the assembled prompt excludes implicit long-term memory recall, `save_memory` / `search_memory` are hidden from effective tools, and terminal completion produces `0` new memory candidates.
2. **Given** an Agent runs in `mode: qa` and attempts to invoke `save_memory` directly, **When** the tool executor validates authorization, **Then** the call is denied (`DENIED`) and audited without modifying memory storage.
3. **Given** an Agent definition omits `mode` or declares `mode: general`, **When** it runs, **Then** existing long-term memory recall, tools, and candidate extraction continue working identically to v0.2.0.
4. **Given** an Agent definition declares an invalid `mode` value (e.g., `mode: staging`), **When** Agents are loaded or diagnosed, **Then** loading fails fast with a clear validation error.

---

### User Story 2 - End-to-End `ProjectContext(projectId, env)` Propagation & Audit Tagging (Priority: P1)

As a QA platform operator running concurrent test runs across multiple business projects and environments (`dev`, `fat`, `uat`, `prod-readonly`), I want every run, model call, tool invocation, session, and structured JSON log line to carry the exact `(projectId, env)` without cross-thread leakage.

**Why this priority**: Multi-project isolation depends on reliable context propagation across virtual threads, parallel read-only tools, delegated child runs, and async hooks before policy gates can trust the active scope.

**Independent Test**: Launch 20 concurrent runs alternating `(proj-A, fat)` and `(proj-B, uat)` with parallel read-only tool calls, then assert 100% of persisted `sessions`, `runs`, `llm_calls`, `tool_invocations`, and prod JSON logs match the initiating `(projectId, env)`.

**Acceptance Scenarios**:

1. **Given** concurrent requests arrive with distinct `(projectId, env)` pairs and trigger parallel read-only tool batches, **When** all runs finish, **Then** every `llm_calls` and `tool_invocations` record stores the exact initiating `project_id` and `env` with zero cross-contamination.
2. **Given** prod logging profile is enabled, **When** a run executes under `(order, fat)`, **Then** JSON log output includes MDC fields `projectId: "order"` and `env: "fat"`.
3. **Given** a request arrives without `projectId` or `env` under default single-node mode, **When** it executes, **Then** it defaults to `projectId = "default"` and `env = "local"`; under multi-project enforced mode, missing headers or body fields are rejected with `400`.
4. **Given** a request passes an invalid identifier such as `../etc` or characters outside `[a-z0-9_-]{1,64}`, **When** validated at API or CLI entry, **Then** it is rejected immediately with `400` (API) or non-zero exit code before starting runtime (CLI).

---

### User Story 3 - Fail-Closed Sandbox & MCP Isolation by `(projectId, env)` (Priority: P2)

As a security-conscious QA lead, I want sandbox allowlist rules and MCP server configurations scoped by `(projectId, env)` so a test run in `(order, fat)` can never hit `(order, uat)` hosts or see `(payment, fat)` MCP tools.

**Why this priority**: Prevents test automation from accidentally mutating a wrong environment (such as UAT/prod) or leaking credentials across business lines.

**Independent Test**: Configure sandbox allowlist rules for `(order, fat)` and `(order, uat)` and an MCP server scoped exclusively to `(payment, fat)`; run in `(order, fat)` and verify access to `uat.order.local` is blocked with zero outbound HTTP calls and `(payment, fat)` MCP tools are invisible and denied.

**Acceptance Scenarios**:

1. **Given** `(order, fat)` allows `fat.order.local` and `(order, uat)` allows `uat.order.local`, **When** a run in `(order, fat)` calls `http_get` against `uat.order.local`, **Then** the sandbox denies the call before any outbound request occurs.
2. **Given** no allowlist rules exist for `(order, prod)`, **When** a run executes in `(order, prod)` and invokes a sandboxed tool, **Then** the sandbox fails closed (deny-all) rather than falling back to allow-all.
3. **Given** an MCP server is configured with `projectId = "payment", env = "fat"` (not `SHARED`), **When** a run executes in `(order, fat)`, **Then** neither tool catalog listing nor `discover_tools` exposes its tools and direct invocation returns `DENIED`.

---

### User Story 4 - Token Project/Env Authorization Gate, CLI Flags & Vue Console Switcher (Priority: P2)

As a platform administrator and QA developer, I want Bearer tokens to enforce `allowedProjects` and `allowedEnvs` before any model call happens, and I want CLI flags (`--project`, `--env`) and a lightweight project/env selector in the Vue debug console so debugging stays frictionless.

**Why this priority**: Completes the security boundary at the HTTP perimeter while preserving developer ergonomics across CLI and `/admin/`.

**Independent Test**: Issue a token restricted to `allowedProjects=[order], allowedEnvs=[fat]`; send run and audit requests for `(payment, fat)` and `(order, uat)` verifying `403` and zero `llm_calls`; run `qos-agent run --project order --env fat --output json` and verify output and database rows.

**Acceptance Scenarios**:

1. **Given** `security.mode=enforced` and a token with `allowedProjects=[order]` and `allowedEnvs=[fat]`, **When** the caller requests a run or audit search for `(payment, fat)` or `(order, uat)`, **Then** the server returns `403 Forbidden` before invoking `AgentService` and `llm_calls` increases by `0`.
2. **Given** a caller executes `qos-agent run --agent smoke --project order --env fat --message "hi" --output json`, **When** the command completes, **Then** stdout JSON and persisted database rows reflect `projectId = "order"` and `env = "fat"`.
3. **Given** a user switches Project / Env in the Vue debug console header, **When** API calls are made from the console, **Then** every request carries `X-Project-Id` and `X-Env` headers.

---

### Edge Cases

- What happens if both HTTP headers (`X-Project-Id` / `X-Env`) and JSON body fields specify conflicting values? Reject with `400 Bad Request` (fail-closed, never silently pick one).
- What happens if `projectId` or `env` contains CR/LF characters or path traversal characters (`..`, `/`, `\`)? Rejected by strict regex `^[a-z0-9][a-z0-9_-]{0,63}$`, and any rejected raw value logged must be CRLF-sanitized with literal `replaceAll("[\r\n]", "_")`.
- What happens to legacy rows migrated from V24? Existing rows in `sessions`, `runs`, `llm_calls`, `tool_invocations` are backfilled with `project_id = 'default'`, `env = 'local'`; existing `sandbox_whitelist` and `mcp_server_configs` rows are backfilled with `project_id = '*'`, `env = '*'` (global baseline / shared) so zero existing tests break.
- What happens if a `QA` Agent explicitly sets `allow_memory_in_qa: true` in frontmatter? Only if explicitly configured `true` may memory tools/recall be enabled, and the effective setting is recorded in audit/profile metadata; default is strictly `false`.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST support `mode` (`QA` or `GENERAL`, default `GENERAL`) and `allow_memory_in_qa` (boolean, default `false`) in `AGENT.md` frontmatter and `Profile`, failing fast on unknown enum values.
- **FR-002**: When `Profile.mode == QA` and `allowMemoryInQa == false`, the runtime MUST skip long-term memory recall in prompt construction, exclude `save_memory` / `search_memory` from effective tools, deny direct calls to those tools (`DENIED`), and suppress post-run async memory candidate extraction regardless of global extraction flags.
- **FR-003**: System MUST provide an immutable `ProjectContext(projectId, env)` validated against `^[a-z0-9][a-z0-9_-]{0,63}$` (with default `default` / `local` in single-node mode and mandatory input in `multi-project-enforced` mode).
- **FR-004**: System MUST propagate `ProjectContext` across all thread boundaries via `RuntimeContextSnapshot` (never `InheritableThreadLocal`, never a second `TaskDecorator`) and publish `projectId` and `env` to MDC and the prod JSON log whitelist.
- **FR-005**: System MUST persist `project_id` and `env` on `sessions`, `runs`, `llm_calls`, `tool_invocations`, `sandbox_whitelist`, and `mcp_server_configs` via dual-track Flyway migration `V25__project_env_isolation.sql` (SQLite and PostgreSQL).
- **FR-006**: Sandbox policy evaluation MUST match only rules scoped to the active `(projectId, env)` or global read-only baseline (`*`, `*`), never leaking rules across projects or environments, and defaulting to deny-all when unmatched.
- **FR-007**: MCP server discovery and tool resolution MUST expose only servers matching active `(projectId, env)` or explicitly marked `SHARED` (`project_id = '*'`, `env = '*'`), denying unauthorized cross-project tool invocations.
- **FR-008**: Under `security.mode=enforced`, token configuration MUST support `allowedProjects` and `allowedEnvs` allowlists (empty list in enforced multi-project mode = deny-all; explicit `["*"]` grants wildcard), rejecting unauthorized run, session, and audit requests with `403` before invoking LLM/tools.
- **FR-009**: CLI `qos-agent run` MUST accept `--project` and `--env` (validating format before Spring context startup) and include `projectId` / `env` in structured JSON output; Vue debug console MUST provide a top-bar Project/Env selector sending `X-Project-Id` / `X-Env`.

### Key Entities

- **AgentMode**: Execution mode enum (`QA`, `GENERAL`) controlling implicit memory policies.
- **ProjectContext**: Immutable `(projectId, env)` scope identifying the active business project and target environment.
- **ScopedTokenGrant**: Security token attributes `allowedProjects` and `allowedEnvs` enforcing perimeter access control.
- **ScopedSandboxRule / ScopedMcpServer**: Existing sandbox whitelist and MCP configuration records extended with `project_id` and `env` columns.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: 100% of runs executed with `mode: qa` produce `0` implicit memory candidate writes and `0` implicit long-term memory injections.
- **SC-002**: Under 20 concurrent multi-project virtual-thread runs with parallel tools, 100% of persisted audit rows and JSON logs match their initiating `(projectId, env)` with `0` cross-thread leaks.
- **SC-003**: 100% of cross-environment sandbox requests, cross-project MCP invocations, and unauthorized project/env API calls are blocked prior to outbound I/O or LLM invocation (`0` leaked calls).
- **SC-004**: All existing v0.2.0 tests plus new `TC-Q02-01` through `TC-Q02-06` pass with `0` failures and `0` errors.

## Assumptions

- Existing single-node deployments that omit `X-Project-Id` / `X-Env` continue working seamlessly via default `(default, local)` unless `qualityos.project.enforce-explicit=true` is enabled.
- Enterprise RBAC/SSO remains out of scope; project/env authorization extends existing Bearer token configuration (`qualityos.security.tokens[*]`).
- Flyway version for Q02 is **V25** (following V24 `drop_team_tasks_tables` completed in Q01).

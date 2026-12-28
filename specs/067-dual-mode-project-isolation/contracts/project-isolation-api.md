# Interface Contracts: PRD-Q02 (`067-dual-mode-project-isolation`)

## 1. `AGENT.md` Frontmatter Extension

```yaml
---
name: qa-regression-bot
mode: qa                  # optional: qa | general (default: general)
allow_memory_in_qa: false # optional boolean (default: false; only relevant when mode: qa)
provider:
  name: deepseek
  model: deepseek-chat
tools: [read_file, http_get]
---
```
- Invalid `mode` value -> fail-fast `IllegalArgumentException` during `AgentLoader.load(...)` and flagged in agent diagnostics.

## 2. HTTP Headers & Request Body Contract

- **Headers**:
  - `X-Project-Id`: optional unless `qualityos.project.enforce-explicit=true`; matches `^[a-z0-9][a-z0-9_-]{0,63}$`
  - `X-Env`: optional unless `qualityos.project.enforce-explicit=true`; matches `^[a-z0-9][a-z0-9_-]{0,63}$`
- **Body fields** (on `POST /api/v1/sessions`, `POST /api/v1/runs`, `POST /api/v1/sandbox/whitelist`, `POST /api/v1/mcp/servers`):
  - Optional `projectId`, `env`
  - If both header and body are provided on run/session creation and differ -> `400 Bad Request` (`code != 0`, standard 5-field `ApiResponse` envelope: `code`, `message`, `data`, `timestamp`, `traceId`).
- **Error Responses (5-field `ApiResponse`)**:
  - Invalid identifier format or missing required scope in enforced mode -> `400 Bad Request`, message mentions invalid/missing `projectId`/`env`.
  - Token lacks permission for target `(projectId, env)` -> `403 Forbidden`, zero LLM/tool execution.
  - Cross-project lookup on `GET /api/v1/sessions/{id}`, `GET /api/v1/runs/{id}`, `GET /api/v1/audit/...` -> `403 Forbidden` (or filtered out of list queries).

## 3. Configuration Properties (`application.yaml`)

```yaml
qualityos:
  project:
    enforce-explicit: false       # true = require X-Project-Id & X-Env on API requests; fail-closed
    default-project-id: default
    default-env: local
  security:
    mode: enforced
    tokens:
      - id: qa-order-fat
        token: ${QA_ORDER_TOKEN}
        allowed-projects: [order]
        allowed-envs: [fat]
```

## 4. CLI Contract (`qos-agent run`)

```bash
qos-agent run --agent <name> --message "<text>" --project <projectId> --env <env> --output json
```
- `--project` default: `default`; `--env` default: `local`.
- Format validation runs **before** Spring Boot startup; invalid values (e.g. `--project "../etc"`) exit non-zero immediately with error on stderr.
- JSON output (`--output json` and `--output json2`) includes top-level `"projectId"` and `"env"` fields.

## 5. Sandbox Whitelist & MCP Admin API Extensions

- `POST /api/v1/sandbox/whitelist`: accepts optional `projectId` (default `"*"`) and `env` (default `"*"`). Responses include `projectId` and `env`.
- `POST /api/v1/mcp/servers` / `PUT /api/v1/mcp/servers/{name}`: accepts optional `projectId` (default `"*"` meaning `SHARED`) and `env` (default `"*"`). Responses include `projectId` and `env`.

## 6. Vue 3 Debug Console Contract (`qualityos-web/src/main/frontend`)

- Top navigation bar (`AdminLayout.vue`) displays compact `Project` and `Env` inputs/selectors persisted to `localStorage` (`qualityos.projectId`, `qualityos.env`, defaulting to `default` / `local`).
- `src/api/client.ts` attaches `X-Project-Id` and `X-Env` on every HTTP & SSE request.
- Zero `v-html` usage; build via `npm ci && npm run build`.

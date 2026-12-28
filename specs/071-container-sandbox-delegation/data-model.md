# Data Model: PRD-Q06 (`071-container-sandbox-delegation`)

## 1. Database Schema — Dual-Track Flyway `V28__delegation_cross_agent_and_sandbox.sql`

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V28__delegation_cross_agent_and_sandbox.sql`)
```sql
ALTER TABLE work_orders ADD COLUMN target_agent TEXT;
ALTER TABLE work_orders ADD COLUMN delegation_chain_json TEXT NOT NULL DEFAULT '[]';
ALTER TABLE work_orders ADD COLUMN execution_backend TEXT NOT NULL DEFAULT 'local';

CREATE INDEX IF NOT EXISTS idx_work_orders_target_agent ON work_orders (target_agent, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_work_orders_parent_run ON work_orders (parent_run_id);
```
> **Implementer check**: Inspect `V12__work_orders.sql` before running tests to confirm whether `created_at` and `parent_run_id` already exist/are indexed with those exact names.

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V28__delegation_cross_agent_and_sandbox.sql`)
Equivalent `ALTER TABLE work_orders ADD COLUMN ...` with `VARCHAR(128)` / `TEXT` / `VARCHAR(32)` and `CREATE INDEX IF NOT EXISTS`.

## 2. Configuration & Domain Constraints

### `ContainerSandboxProperties` (`qualityos.sandbox.shell.*`)
- `backend`: `local` (default) | `docker` | `k8s`
- `docker.imageAllowlist`: `List<String>` of allowed prefixes (empty list when `backend=docker` -> deny all images, fail-closed)
- `docker.defaultImage`: must match `imageAllowlist`
- `docker.cpus`: default `"1.0"`
- `docker.memory`: default `"512m"`
- `docker.pidsLimit`: default `128`
- `docker.user`: default `"65534:65534"` (non-root `nobody`)
- `docker.tmpfsSize`: default `"64m"`
- `docker.defaultNetwork`: default `"none"`
- `docker.envNetworks`: `Map<String, String>` keyed by `"<projectId>:<env>"` -> isolated Docker network name

### `Profile` Delegation Constraints
- `allowedDelegates`: `List<String>` (default empty = cross-Agent disabled)
- `maxDelegationDepth`: `int` (default `1`, hard ceiling `2`; values `> 2` or `< 0` rejected at load)

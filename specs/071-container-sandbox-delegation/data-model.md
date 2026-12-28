# Data Model: PRD-Q06 (`071-container-sandbox-delegation`)

## 1. Database Schema — Dual-Track Flyway `V28__delegation_cross_agent_and_sandbox.sql`

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V28__delegation_cross_agent_and_sandbox.sql`)
> **Verified against `V12__work_orders.sql`**: `work_orders` ALREADY defines `target_profile_name`, `created_at`, and `idx_work_orders_parent_run`. Do **NOT** add duplicate `target_agent` or `idx_work_orders_parent_run` — reuse `target_profile_name` and add ONLY the 2 new columns + target profile index below.

```sql
ALTER TABLE work_orders ADD COLUMN delegation_chain_json TEXT NOT NULL DEFAULT '[]';
ALTER TABLE work_orders ADD COLUMN execution_backend TEXT NOT NULL DEFAULT 'local';

CREATE INDEX IF NOT EXISTS idx_work_orders_target_profile
    ON work_orders (target_profile_name, created_at DESC);
```

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V28__delegation_cross_agent_and_sandbox.sql`)
```sql
ALTER TABLE work_orders ADD COLUMN IF NOT EXISTS delegation_chain_json TEXT NOT NULL DEFAULT '[]';
ALTER TABLE work_orders ADD COLUMN IF NOT EXISTS execution_backend VARCHAR(32) NOT NULL DEFAULT 'local';

CREATE INDEX IF NOT EXISTS idx_work_orders_target_profile
    ON work_orders (target_profile_name, created_at DESC);
```

## 2. Configuration & Domain Constraints

### `ContainerSandboxProperties` (`qualityos.sandbox.shell.*`)
- `backend`: `local` (default) | `docker` | `k8s`
- `docker.imageAllowlist`: `List<String>` of allowed prefixes (empty list when `backend=docker` -> deny all images, fail-closed; every image must match `^[a-zA-Z0-9][a-zA-Z0-9._:/@-]{0,255}$` — never starting with `-`)
- `docker.defaultImage`: must match `imageAllowlist`
- `docker.cpus`: default `"1.0"`
- `docker.memory`: default `"512m"`
- `docker.pidsLimit`: default `128`
- `docker.user`: default `"65534:65534"` (non-root `nobody`)
- `docker.tmpfsSize`: default `"64m"`
- `docker.defaultNetwork`: default `"none"`
- `docker.envNetworks`: `Map<String, String>` keyed by bracketed `"<projectId>:<env>"` (in YAML: `"[order:fat]": "qos-net-order-fat"`) -> isolated Docker network name validated against `^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$`

### `Profile.DelegationConfig` Constraints
- Extends existing 5-arg `Profile.DelegationConfig` (keep 5-arg compat ctor!) with:
  - `maxDepth`: `Integer` (nullable -> falls back to global default `1`; explicit value validated to `0..2`, hard ceiling `2`)
  - `allowAsync`: `boolean` (default `false`)
- `AGENT.md` frontmatter supports `delegation.allowed_delegates: [a, b]` as shorthand sugar mapped to `DelegationTargetRule` entries alongside existing `allowed_targets` (default empty = cross-Agent disabled).

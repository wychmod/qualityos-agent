ALTER TABLE work_orders ADD COLUMN IF NOT EXISTS delegation_chain_json TEXT NOT NULL DEFAULT '[]';
ALTER TABLE work_orders ADD COLUMN IF NOT EXISTS execution_backend VARCHAR(32) NOT NULL DEFAULT 'local';

CREATE INDEX IF NOT EXISTS idx_work_orders_target_profile
    ON work_orders (target_profile_name, created_at DESC);

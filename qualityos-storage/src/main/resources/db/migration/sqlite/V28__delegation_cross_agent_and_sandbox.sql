ALTER TABLE work_orders ADD COLUMN delegation_chain_json TEXT NOT NULL DEFAULT '[]';
ALTER TABLE work_orders ADD COLUMN execution_backend TEXT NOT NULL DEFAULT 'local';

CREATE INDEX IF NOT EXISTS idx_work_orders_target_profile
    ON work_orders (target_profile_name, created_at DESC);

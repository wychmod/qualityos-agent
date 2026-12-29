-- V27: PRD-Q04 补齐媒体附件的 detail_level / alt_text（PostgreSQL 档）。
-- 与 sqlite/V27__media_attachment_detail_alt.sql 语义同构；既有行自动回落 auto / 空串。

ALTER TABLE media_attachments
    ADD COLUMN IF NOT EXISTS detail_level VARCHAR(16) NOT NULL DEFAULT 'auto';

ALTER TABLE media_attachments
    ADD COLUMN IF NOT EXISTS alt_text VARCHAR(512) NOT NULL DEFAULT '';

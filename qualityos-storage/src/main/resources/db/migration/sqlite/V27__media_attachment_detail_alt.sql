-- V27: PRD-Q04 补齐媒体附件的 detail_level / alt_text（SQLite 档）。
-- 上传时指定的精细化档位与替代文本此前只回显未持久化；本迁移以带默认值的 NOT NULL 列补齐，
-- 既有行自动回落 auto / 空串，保持向后兼容。

ALTER TABLE media_attachments
    ADD COLUMN detail_level TEXT NOT NULL DEFAULT 'auto';

ALTER TABLE media_attachments
    ADD COLUMN alt_text TEXT NOT NULL DEFAULT '';

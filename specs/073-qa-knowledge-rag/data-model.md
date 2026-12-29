# Data Model: PRD-Q08 (`073-qa-knowledge-rag`)

## 1. Database Schema — Dual-Track Flyway `V29__qa_knowledge_domain_rag.sql`

> **Isolation Note**: QA domain knowledge isolates by `project_id` (shared across environments `dev`/`fat`/`uat` of the same project). Existing V23 `uk_knowledge_documents_kb_sha256` is narrowed to `WHERE source_key IS NULL` so two distinct `source_key`s with identical content in the same project KB do not collide.

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V29__qa_knowledge_domain_rag.sql`)
```sql
-- V29: PRD-Q08 QA domain knowledge dimensions on existing V23 tables (SQLite)

ALTER TABLE knowledge_bases ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_bases ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_knowledge_bases_project ON knowledge_bases (project_id, env);

ALTER TABLE knowledge_documents ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_documents ADD COLUMN doc_type TEXT NOT NULL DEFAULT 'GENERIC';
ALTER TABLE knowledge_documents ADD COLUMN source_key TEXT;
ALTER TABLE knowledge_documents ADD COLUMN version TEXT NOT NULL DEFAULT '1';
ALTER TABLE knowledge_documents ADD COLUMN metadata_json TEXT NOT NULL DEFAULT '{}';
ALTER TABLE knowledge_documents ADD COLUMN tags_json TEXT NOT NULL DEFAULT '[]';

DROP INDEX IF EXISTS uk_knowledge_documents_kb_sha256;
CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_documents_kb_sha256
    ON knowledge_documents (kb_id, sha256)
    WHERE source_key IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_docs_project_source_key
    ON knowledge_documents (project_id, source_key)
    WHERE source_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_knowledge_docs_project_doctype
    ON knowledge_documents (project_id, doc_type, version);

ALTER TABLE knowledge_chunks ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_chunks ADD COLUMN doc_type TEXT NOT NULL DEFAULT 'GENERIC';
ALTER TABLE knowledge_chunks ADD COLUMN source_key TEXT;
ALTER TABLE knowledge_chunks ADD COLUMN version TEXT NOT NULL DEFAULT '1';
ALTER TABLE knowledge_chunks ADD COLUMN metadata_json TEXT NOT NULL DEFAULT '{}';
ALTER TABLE knowledge_chunks ADD COLUMN tags_json TEXT NOT NULL DEFAULT '[]';

CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_project_doctype
    ON knowledge_chunks (project_id, doc_type, version);
```

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V29__qa_knowledge_domain_rag.sql`)
```sql
-- V29: PRD-Q08 QA domain knowledge dimensions on existing V23 tables (PostgreSQL)

ALTER TABLE knowledge_bases ADD COLUMN IF NOT EXISTS project_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_bases ADD COLUMN IF NOT EXISTS env VARCHAR(64) NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_knowledge_bases_project ON knowledge_bases (project_id, env);

ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS project_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'GENERIC';
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS source_key VARCHAR(512);
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS version VARCHAR(64) NOT NULL DEFAULT '1';
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS metadata_json TEXT NOT NULL DEFAULT '{}';
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS tags_json TEXT NOT NULL DEFAULT '[]';

DROP INDEX IF EXISTS uk_knowledge_documents_kb_sha256;
CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_documents_kb_sha256
    ON knowledge_documents (kb_id, sha256)
    WHERE source_key IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uk_knowledge_docs_project_source_key
    ON knowledge_documents (project_id, source_key)
    WHERE source_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_knowledge_docs_project_doctype
    ON knowledge_documents (project_id, doc_type, version);

ALTER TABLE knowledge_chunks ADD COLUMN IF NOT EXISTS project_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_chunks ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'GENERIC';
ALTER TABLE knowledge_chunks ADD COLUMN IF NOT EXISTS source_key VARCHAR(512);
ALTER TABLE knowledge_chunks ADD COLUMN IF NOT EXISTS version VARCHAR(64) NOT NULL DEFAULT '1';
ALTER TABLE knowledge_chunks ADD COLUMN IF NOT EXISTS metadata_json TEXT NOT NULL DEFAULT '{}';
ALTER TABLE knowledge_chunks ADD COLUMN IF NOT EXISTS tags_json TEXT NOT NULL DEFAULT '[]';

CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_project_doctype
    ON knowledge_chunks (project_id, doc_type, version);
```

## 2. QA Chunk Metadata Schema (`metadata_json` + `tags_json`)
- `tags_json`: 规范化（去重排序）的 JSON 字符串数组，`tag` 过滤在 SQL WHERE 中对它做方言精确匹配（SQLite `json_each` / PostgreSQL `jsonb_array_elements_text`），不与解析器元数据混用模糊 LIKE。
- `metadata_json` 通用键：`tags` (`List<String>`)、`sourceKey` (`String`)、`version` (`String`)
- `section_path`：复用既有 `knowledge_chunks.heading_path` 列（063 schema），不另建冗余列。
- `OPENAPI_SPEC`: `httpMethod`, `apiPath`, `operationId`
- `SQL_DDL`: `tableName`, `primaryKeys`, `foreignKeys`
- `DEFECT_HISTORY`: `defectId`, `severity`, `module`, `fixCommit`
- `CODE_SUMMARY`: `filePath`, `symbolName`, `commitSha`

## 3. Ingest Status
- `INDEXED`：首次写入
- `SKIPPED_UNCHANGED`：`sha256` 与 `docType/version/tags` 均未变化（零 Embedding）
- `UPDATED`：`sha256` 未变但 `docType/version/tags` 变化，仅短事务更新文档与分块元数据（零 Embedding）
- `REPLACED`：内容变化，原子替换分块与向量

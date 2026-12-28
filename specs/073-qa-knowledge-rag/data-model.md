# Data Model: PRD-Q08 (`073-qa-knowledge-rag`)

## 1. Database Schema — Dual-Track Flyway `V30__qa_knowledge_domain_rag.sql`

### SQLite (`qualityos-storage/src/main/resources/db/migration/sqlite/V30__qa_knowledge_domain_rag.sql`)
```sql
-- V30: PRD-Q08 QA domain knowledge dimensions on existing V23 tables (SQLite)

ALTER TABLE knowledge_bases ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_bases ADD COLUMN env TEXT NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_knowledge_bases_project ON knowledge_bases (project_id, env);

ALTER TABLE knowledge_documents ADD COLUMN project_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_documents ADD COLUMN doc_type TEXT NOT NULL DEFAULT 'GENERIC';
ALTER TABLE knowledge_documents ADD COLUMN source_key TEXT;
ALTER TABLE knowledge_documents ADD COLUMN version TEXT NOT NULL DEFAULT '1';
ALTER TABLE knowledge_documents ADD COLUMN metadata_json TEXT NOT NULL DEFAULT '{}';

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

CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_project_doctype
    ON knowledge_chunks (project_id, doc_type, version);
```

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V30__qa_knowledge_domain_rag.sql`)
Equivalent `ALTER TABLE ... ADD COLUMN` with `VARCHAR(64)` / `VARCHAR(32)` / `VARCHAR(512)` / `TEXT` and partial unique index `WHERE source_key IS NOT NULL`.

## 2. QA Chunk Metadata Schema (`metadata_json`)
- Common keys: `tags` (`List<String>`), `sourceKey` (`String`), `version` (`String`)
- `OPENAPI_SPEC`: `httpMethod`, `apiPath`, `operationId`
- `SQL_DDL`: `tableName`, `primaryKeys`, `foreignKeys`
- `DEFECT_HISTORY`: `defectId`, `severity`, `module`, `fixCommit`
- `CODE_SUMMARY`: `filePath`, `symbolName`, `commitSha`

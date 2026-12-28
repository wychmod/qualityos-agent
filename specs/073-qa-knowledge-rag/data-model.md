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

CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_project_doctype
    ON knowledge_chunks (project_id, doc_type, version);
```

### PostgreSQL (`qualityos-storage/src/main/resources/db/migration/postgresql/V29__qa_knowledge_domain_rag.sql`)
```sql
-- V29: PRD-Q08 QA domain knowledge dimensions on existing V23 tables (PostgreSQL)

ALTER TABLE knowledge_bases ADD COLUMN IF NOT EXISTS project_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_bases ADD COLUMN IF NOT EXISTS env VARCHAR(32) NOT NULL DEFAULT 'local';
CREATE INDEX IF NOT EXISTS idx_knowledge_bases_project ON knowledge_bases (project_id, env);

ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS project_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'GENERIC';
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS source_key VARCHAR(512);
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS version VARCHAR(64) NOT NULL DEFAULT '1';
ALTER TABLE knowledge_documents ADD COLUMN IF NOT EXISTS metadata_json TEXT NOT NULL DEFAULT '{}';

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

CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_project_doctype
    ON knowledge_chunks (project_id, doc_type, version);
```

## 2. QA Chunk Metadata Schema (`metadata_json`)
- Common keys: `tags` (`List<String>`), `sourceKey` (`String`), `version` (`String`)
- `OPENAPI_SPEC`: `httpMethod`, `apiPath`, `operationId`
- `SQL_DDL`: `tableName`, `primaryKeys`, `foreignKeys`
- `DEFECT_HISTORY`: `defectId`, `severity`, `module`, `fixCommit`
- `CODE_SUMMARY`: `filePath`, `symbolName`, `commitSha`

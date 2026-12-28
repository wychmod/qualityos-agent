# Research & Technical Decisions: PRD-Q08 (`073-qa-knowledge-rag`)

## R-01: Enhancing Existing `qualityos-knowledge` (063/V23) Instead of Rebuilding
- **Decision**: Extend the existing `qualityos-knowledge` module and V23 tables via `V30__qa_knowledge_domain_rag.sql` (`ALTER TABLE`).
- **Rationale**: Upstream 063 already delivered `knowledge_bases`, `knowledge_index_generations`, `knowledge_documents`, `knowledge_chunks`, `knowledge_embeddings`, FTS5 virtual table + triggers, `TwoStageIndexPipeline`, and `JdbcKnowledgeChunkStore`. Extending them avoids schema collisions, preserves `/admin/knowledge` and `qos-agent kb`, and focuses 100% of effort on QA-specific parsers, project isolation, and versioned upserts.

## R-02: Auto-Provisioning Default Project Knowledge Base
- **Decision**: When callers use the simplified `/api/v1/knowledge/documents` API (without creating an explicit `kbId`), `QaKnowledgeServiceImpl` resolves or auto-creates a dedicated default KB per project (`kb_qa_<projectId>`), storing all QA domain documents under `project_id = <projectId>` with `source_key` uniqueness per project.
- **Rationale**: Gives QA teams & Q07 workflows a zero-ceremony `POST /api/v1/knowledge/documents` + `search_qa_knowledge` UX while remaining 100% compatible with explicit `kbId` management from 063.

## R-03: External Embedding I/O Outside DB Transactions
- **Decision**: `QaKnowledgeServiceImpl.ingest(...)` follows a 3-step pipeline:
  1. Read existing `(project_id, source_key)` `sha256` -> if identical, return `SKIPPED_UNCHANGED` (`0` embedding calls).
  2. Parse & chunk in memory, then call `EmbeddingProvider.embed(chunkTexts)` **outside any DB transaction** (if provider fails -> throw exception immediately, leaving old DB state untouched!).
  3. Open a single short DB transaction to delete old document/chunks for `(project_id, source_key)` and insert the new document, chunks, and embeddings atomically (SQLite FTS5 triggers keep `knowledge_chunks_fts` in sync automatically!).
- **Rationale**: Guarantees zero partial indexes on embedding failure, zero dual-version ghost chunks on update, and zero held DB locks during network calls.

## R-04: Explicit `LEXICAL_ONLY` Degradation on Search
- **Decision**: During search, if `EmbeddingProvider` is enabled and throws/times out, catch and fall back to FTS5 / `tsvector` lexical search ONLY when `fallbackToLexicalOnEmbeddingFailure = true`, setting `degradedMode = "LEXICAL_ONLY"` on `QaKnowledgeSearchResult` so callers and Agents know semantic scoring was bypassed.
- **Rationale**: Satisfies `TC-Q08-06` transparently without fabricating vector similarity scores.

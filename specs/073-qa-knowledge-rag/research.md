# Research & Technical Decisions: PRD-Q08 (`073-qa-knowledge-rag`)

## R-01: Enhancing Existing `qualityos-knowledge` (063/V23) Instead of Rebuilding
- **Decision**: Extend the existing `qualityos-knowledge` module and V23 tables via **`V29__qa_knowledge_domain_rag.sql`** (`ALTER TABLE`, renumbered from V30 so Q08 runs cleanly before Q07 `V30` in strictly monotonic Flyway order). Also drop and recreate `uk_knowledge_documents_kb_sha256` as a partial unique index `WHERE source_key IS NULL` so identical content stored under two distinct `source_key` values does not collide.
- **Rationale**: Upstream 063 already delivered `knowledge_bases`, `knowledge_index_generations`, `knowledge_documents`, `knowledge_chunks`, `knowledge_embeddings`, FTS5 virtual table + triggers, `TwoStageIndexPipeline`, and `JdbcKnowledgeChunkStore`. Extending them avoids schema collisions, preserves `/admin/knowledge` and `qos-agent kb`, and focuses 100% of effort on QA-specific parsers, project isolation, and versioned upserts.

## R-02: Auto-Provisioning Default Project Knowledge Base + Active Generation
- **Decision**: When callers use the dedicated `QaKnowledgeApiController` (`/api/v1/knowledge/documents`), `QaKnowledgeServiceImpl` resolves or auto-creates a dedicated default KB per project (`kb_qa_<projectId>`) **together with an active `knowledge_index_generations` row `kgen_qa_<projectId>` (`status='ACTIVE'`, `generation_no=1`) and sets `knowledge_bases.active_generation_id = 'kgen_qa_<projectId>'`**. QA domain knowledge isolates by `project_id` (shared across environments of the same project).
- **Rationale**: `JdbcKnowledgeChunkStore` filters chunks through `active_generation_id`; without provisioning and activating `kgen_qa_<projectId>`, queries would return `0` hits.

## R-03: External Embedding I/O Outside DB Transactions & Ordered Deletion
- **Decision**: `QaKnowledgeServiceImpl.ingest(...)` follows a 3-step pipeline serialized per `(project_id, source_key)` via `ReentrantLock` (never `synchronized`):
  1. Read existing `(project_id, source_key)` `sha256` -> if identical, return `SKIPPED_UNCHANGED` (`0` embedding calls).
  2. Parse & chunk in memory, then call existing single-item `EmbeddingProvider.embed(String)` per chunk **outside any DB transaction** (if provider fails -> throw exception immediately, leaving old DB state untouched!).
  3. Open a single short DB transaction to delete old rows in strict FK/child-first order (`knowledge_embeddings` by `chunk_id` -> `knowledge_chunks` -> `knowledge_documents` -> `flush()`) and insert the new document, chunks, and embeddings atomically (SQLite FTS5 triggers keep `knowledge_chunks_fts` in sync automatically!).
- **Rationale**: Guarantees zero partial indexes on embedding failure, zero orphaned embeddings or dual-version ghost chunks on update, and zero held DB locks during network calls.

## R-04: SQL WHERE Pre-Filtering & Explicit `LEXICAL_ONLY` Degradation on Search
- **Decision**: Push `c.project_id = ?` and optional `c.doc_type = ?` / `c.version = ?` into SQL `WHERE` clauses inside `JdbcKnowledgeChunkStore` BEFORE `LIMIT topK` (never post-filtering in Java after truncation). During search, if `EmbeddingProvider` is enabled and throws/times out, catch and fall back to FTS5 / `tsvector` lexical search ONLY when `fallbackToLexicalOnEmbeddingFailure = true`, setting `degradedMode = "LEXICAL_ONLY"` on `QaKnowledgeSearchResult`.
- **Rationale**: Prevents empty/undercounted filtered searches and satisfies `TC-Q08-06` transparently without fabricating vector similarity scores.

# Feature Specification: QA Domain Knowledge Base & Hybrid RAG Enhancement (`qualityos-knowledge`)

**Feature Branch**: `073-qa-knowledge-rag`

**Created**: 2026-12-28

**Status**: Implemented

**Input**: PRD-Q08 (`docs/requirements/qualityos/Q08-qa-knowledge-rag.md`) — Enhance the existing `qualityos-knowledge` module (delivered in V23 with SQLite FTS5 / PostgreSQL `tsvector` + two-stage double-buffered RRF hybrid indexing) with QA-specific structure-aware parsing & chunking (`PRD_MARKDOWN`, `OPENAPI_SPEC` with `$ref` expansion, `SQL_DDL`, `DEFECT_HISTORY`, `CODE_SUMMARY`), strict `project_id` isolation (shared across `env`s of the same project) & upsert-by-`sourceKey` idempotency (Flyway **V29**), prompt-injection-proof read-only parallelizable tool `search_qa_knowledge`, SQL WHERE metadata pre-filtering (`docType`, `version`, `tag`), explicit `LEXICAL_ONLY` degradation reporting, and `/api/v1/knowledge/*` management APIs.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Five QA Structure-Aware Parsers & Fidelity Chunking (Priority: P1)

As a QA engineer ingesting product requirements, OpenAPI 3.0 specs, SQL schemas, historical bug reports, and code diff summaries, I want each asset parsed according to its true structural unit (OpenAPI per endpoint with `$ref` inlined, SQL per `CREATE TABLE`, PRD with H1–H3 breadcrumb paths, defects per bug record, code per class/method diff) with zero mid-JSON truncation.

**Why this priority**: Naive character-window splitting destroys OpenAPI schemas and DDL constraints, causing hallucinated API fields and missed boundary cases.

**Independent Test**: `TC-Q08-01` passes — all 5 real QA sample documents produce accurate chunk counts, full `sectionPath` breadcrumbs, complete OpenAPI `$ref` expansion, and zero truncated JSON/DDL blocks.

**Acceptance Scenarios**:

1. **Given** an OpenAPI 3.0 YAML document containing 20 endpoints and shared `#/components/schemas/*` `$ref` definitions, **When** ingested as `OPENAPI_SPEC`, **Then** each endpoint becomes a self-contained chunk with all referenced request/response fields and enums expanded inline (guarded against circular `$ref`) and zero broken syntax.
2. **Given** `PRD_MARKDOWN`, `SQL_DDL`, `DEFECT_HISTORY`, and `CODE_SUMMARY` inputs, **When** parsed and chunked, **Then** every chunk retains its structured `sectionPath` breadcrumb, metadata (`docType`, `sourceKey`, `version`, `tags`), and intact structural boundaries.

---

### User Story 2 - Hybrid RRF Retrieval, Metadata Filtering & Idempotent Version Upsert (Priority: P1)

As a QA Agent looking up exact error codes (`ERR_PAY_9001`), API paths, or paraphrased business rules, I want hybrid BM25/FTS + vector RRF retrieval to rank exact symbols and semantic paraphrases at Top-1, filter strictly by `docType`/`version`/`tag`, skip re-embedding when `sourceKey` content hash is unchanged, and atomically replace old versions so obsolete rules never reappear.

**Why this priority**: Eliminates contradictory dual-version rules ("7-day return" vs "15-day return") and guarantees high recall on both exact symbols and natural-language queries.

**Independent Test**: `TC-Q08-02` and `TC-Q08-03` pass — exact error code hits Top-1, semantic paraphrase hits Top-1, `docType=DEFECT_HISTORY` filter excludes other types, identical re-import invokes `0` embedding calls, and v2 update removes v1 chunks completely.

**Acceptance Scenarios**:

1. **Given** 15 indexed QA documents with a deterministic stub `EmbeddingProvider` and SQLite FTS5, **When** searching exact code `ERR_PAY_9001`, a zero-word-overlap synonym query, and `docType = DEFECT_HISTORY`, **Then** each hits the exact expected Top-1 chunk with `sourceKey`, `sectionPath`, `score`, and `snippet`.
2. **Given** `order-rules.md` v1 ("7 days") is imported under `(order, source_key=order-rules.md)`, **When** identical content is re-imported, **Then** embedding calls increase by `0`; **When** updated to v2 ("15 days"), **Then** searching "return window" returns ONLY "15 days" and v1 chunk count is `0`; **When** deleted, search returns empty.

---

### User Story 3 - Project Hard Isolation, Prompt-Injection-Proof `search_qa_knowledge` Tool & Degradation Handling (Priority: P1)

As a security-minded QA lead running multiple projects in `mode: qa`, I want `search_qa_knowledge` (read-only, parallelizable) to bind strictly to `ProjectContextHolder.current()`, ignoring any `projectId` injected by the LLM, returning `0` cross-project hits, and explicitly flagging `degradedMode = LEXICAL_ONLY` when the embedding provider is unavailable rather than fabricating scores or leaving half-written indexes.

**Why this priority**: Prevents cross-project data leaks via Prompt Injection and ensures graceful, transparent fallback during embedding outages.

**Independent Test**: `TC-Q08-04`, `TC-Q08-05`, and `TC-Q08-06` pass — zero cross-project hits, `403` for unauthorized tokens, `mode: qa` Agent cites `sourceKey` in Q03 structured output with zero implicit memory writes, and embedding outage fails ingest atomically while flagging `LEXICAL_ONLY` on search.

**Acceptance Scenarios**:

1. **Given** projects `order` and `payment` each ingest sensitive business rules, **When** a run in `(payment, fat)` calls `search_qa_knowledge` (even querying `order`-specific terms or passing forged project arguments), **Then** returned `order` hits = `0` and unauthorized REST tokens receive `403`.
2. **Given** a `mode: qa` Agent (whose `Profile` explicitly declares `search_qa_knowledge` in `tools`) generates test cases with Q03 `qa.test_cases.v1`, **When** it calls `search_qa_knowledge`, **Then** it cites returned `sourceKey`s in structured output with `0` implicit memory reads/writes.
3. **Given** the configured `EmbeddingProvider` times out or fails, **When** ingesting a new document, **Then** the transaction fails cleanly without leaving partial chunks/indexes; **When** searching with lexical fallback enabled, **Then** results return with explicit `degradedMode = LEXICAL_ONLY`.

---

### Edge Cases

- What if an OpenAPI document has circular `$ref` references (e.g. `Node -> children -> Node`)? Detect visited `$ref` stack per branch and emit a compact `{ "$circularRef": "#/components/schemas/Node" }` marker instead of `StackOverflowError`.
- What if a single retrieved chunk is huge? Enforce 019 context budget caps (`topK` max + per-chunk max character cap) in `search_qa_knowledge` output.
- What about existing 063 (`V23`) knowledge base tests? All existing `knowledge_bases`, `retrieve_knowledge`, CLI `kb`, and `/admin/knowledge` tests MUST remain 100% passing (defaulting `project_id = 'default'`, `doc_type = 'GENERIC'`).

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: System MUST enhance the existing `qualityos-knowledge` module (and `qualityos-core/knowledge/` contracts, keeping `core` zero-dependency on `knowledge`) — DO NOT create a duplicate module or recreate V23 tables.
- **FR-002**: System MUST extend V23 tables via dual-track Flyway `V29__qa_knowledge_domain_rag.sql` adding `project_id`, `env`, `doc_type`, `source_key`, `version`, `metadata_json`, and `tags_json` columns/indexes and relaxing `uk_knowledge_documents_kb_sha256` to a partial unique index `WHERE source_key IS NULL` while preserving 100% backward compatibility with V23 data. `knowledge_chunks` keeps using existing `heading_path` as its `sectionPath` and stores tags in `tags_json` for dialect-exact SQL filtering. QA domain knowledge isolates by `project_id` (shared across environments `dev`/`fat`/`uat` of the same project).
- **FR-003**: System MUST implement structure-aware parsers/chunkers for `PRD_MARKDOWN`, `OPENAPI_SPEC` (with cycle-safe `$ref` expansion, YAML `SafeConstructor` + strict `LoaderOptions`, and 5 MiB payload cap), `SQL_DDL`, `DEFECT_HISTORY` (with strict YAML/JSON limits), and `CODE_SUMMARY`.
- **FR-004**: System MUST enforce upsert-by-`(project_id, source_key)` idempotency (same `sha256` -> 0 embedding calls; changed content -> per-key `ReentrantLock` + atomic short-tx replacement deleting `knowledge_embeddings` -> `knowledge_chunks` -> `knowledge_documents` -> `flush()` before inserting new rows with 0 stale/orphaned rows) and perform all external `EmbeddingProvider.embed(String)` HTTP calls OUTSIDE DB transactions. Auto-provisioned `kb_qa_<projectId>` MUST also create and activate `kgen_qa_<projectId>` (`status='ACTIVE'`, `generation_no=1`, `knowledge_bases.active_generation_id = 'kgen_qa_<projectId>'`).
- **FR-005**: System MUST support RRF hybrid search with **SQL WHERE pre-filtering** (`c.project_id = ?`, optional `c.doc_type = ?`, `c.version = ?`) inside `ChunkStore`/`JdbcKnowledgeChunkStore` before `LIMIT topK` (never post-filtering in Java after truncation), returning `sourceKey`, `sectionPath`, `score`, `snippet`, and explicit `degradedMode = LEXICAL_ONLY` when embedding fails during search.
- **FR-006**: System MUST expose built-in tool `search_qa_knowledge` (`@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`) reading `projectId` exclusively from `ProjectContextHolder.current()` (never trusting LLM-supplied `projectId`) and dedicated `QaKnowledgeApiController` (`@RequestMapping("/api/v1/knowledge")`) exposing `POST/GET/DELETE /api/v1/knowledge/documents` (batch max 50 docs) and `POST /api/v1/knowledge/search` enforced by `AccessAuthorizer.requireAuthenticated` + `principal.permitsProject`.

### Key Entities

- **QaDocType**: Enum `PRD_MARKDOWN`, `OPENAPI_SPEC`, `SQL_DDL`, `DEFECT_HISTORY`, `CODE_SUMMARY`, `GENERIC`.
- **QaKnowledgeDocumentRequest / Result**: Project-scoped ingest payload (`sourceKey`, `docType`, `version`, `tags`, `content`) and idempotency status (`INDEXED | SKIPPED_UNCHANGED | REPLACED | UPDATED`; `UPDATED` 表示内容哈希未变但 `docType/version/tags` 变化、仅更新元数据且不重新嵌入)。
- **QaKnowledgeHit**: Retrieval hit (`sourceKey`, `docType`, `version`, `sectionPath`, `score`, `snippet`)；`sectionPath` 复用 `knowledge_chunks.heading_path` 列，引用串由 `sourceKey + sectionPath` 组合，不再单独落 `citation` 字段。

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: All 5 QA doc types preserve structural integrity with `0` truncated OpenAPI endpoints or SQL tables.
- **SC-002**: `0` cross-project hits in `search_qa_knowledge` and REST search; `0` dual-version ghost chunks after update.
- **SC-003**: `0` redundant embedding calls on unchanged re-imports.
- **SC-004**: `TC-Q08-01` through `TC-Q08-06` and all existing 063 `qualityos-knowledge` tests pass with `0` failures.

## Assumptions

- Builds directly on existing `qualityos-knowledge` (V23) and Q02 (`067`) `ProjectContext`.
- Flyway version is **V29** (`V29__qa_knowledge_domain_rag.sql`), executed **before** Q07 (`072`, **V30**) so DAG order and Flyway order are both strictly monotonic.
- Uses existing SQLite FTS5 (`knowledge_chunks_fts`) + in-JVM BLOB cosine similarity on SQLite and PostgreSQL `tsvector` + `BYTEA`/`VectorIndexExtension` scoring on PostgreSQL (matching existing `JdbcKnowledgeChunkStore`, zero `pgvector` extension required).

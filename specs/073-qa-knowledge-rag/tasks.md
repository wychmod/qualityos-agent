# Tasks: QA Domain Knowledge Base & Hybrid RAG Enhancement (PRD-Q08)

**Input**: Design documents from `specs/073-qa-knowledge-rag/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/qa-knowledge-api.md`

## Mandatory Execution Guardrails
- **ENHANCE** existing `qualityos-knowledge` & V23 tables — DO NOT recreate `knowledge_documents` / `knowledge_chunks`.
- Keep `qualityos-core` zero-dependency on `qualityos-knowledge`; verify `ToolAttributesClassificationTest` & `ToolSandboxWiringTest`.
- Perform external `EmbeddingProvider` HTTP calls OUTSIDE DB transactions; zero `synchronized` around HTTP/DB I/O.
- `search_qa_knowledge` MUST read `projectId` exclusively from `ProjectContextHolder.current()`.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Foundational Contracts & V30 Migration

- [ ] T001 [P] Create `QaDocType`, `QaDocumentIngestRequest`, `QaDocumentIngestResult`, `QaKnowledgeSearchRequest`, `QaKnowledgeHit`, `QaKnowledgeSearchResult`, and `QaKnowledgeService` port in `qualityos-core/src/main/java/com/qualityos/core/knowledge/`
- [ ] T002 Create dual-track Flyway migrations extending V23 tables in `qualityos-storage/src/main/resources/db/migration/sqlite/V30__qa_knowledge_domain_rag.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V30__qa_knowledge_domain_rag.sql`
- [ ] T003 Update `KnowledgeBaseEntity`, `KnowledgeDocumentEntity`, `KnowledgeChunkEntity`, and `JdbcKnowledgeChunkStore` to persist & filter by `project_id`, `doc_type`, `source_key`, `version`, and `metadata_json` while keeping all 063 queries backward-compatible in `qualityos-storage/src/main/java/com/qualityos/storage/knowledge/`
- [ ] T004 [P] Add V30 migration test verifying V23 backfill defaults and `(project_id, source_key)` uniqueness in `qualityos-storage/src/test/java/com/qualityos/storage/knowledge/MigrationV30QaKnowledgeTest.java`

---

## Phase 2: User Story 1 - Five QA Structure-Aware Parsers & Chunkers (Priority: P1) 🎯 MVP

**Goal**: Fidelity chunking for `PRD_MARKDOWN`, `OPENAPI_SPEC` (with cycle-safe `$ref` expansion), `SQL_DDL`, `DEFECT_HISTORY`, and `CODE_SUMMARY`.
**Independent Test**: `TC-Q08-01` passes.

- [ ] T005 [P] [US1] Implement `OpenApiSpecParser` chunking per `path + method` with recursive cycle-safe `#/components/schemas/*` `$ref` inlining and zero mid-object truncation in `qualityos-knowledge/src/main/java/com/qualityos/knowledge/parser/OpenApiSpecParser.java`
- [ ] T006 [P] [US1] Implement `SqlDdlParser` chunking per full `CREATE TABLE` statement preserving table name, PK/FK, and column comments in `qualityos-knowledge/src/main/java/com/qualityos/knowledge/parser/SqlDdlParser.java`
- [ ] T007 [P] [US1] Implement `DefectHistoryParser` and `CodeSummaryParser` plus `QaDocumentChunkerRouter` (routing `PRD_MARKDOWN` with H1–H3 breadcrumbs via `MarkdownAwareChunker`) in `qualityos-knowledge/src/main/java/com/qualityos/knowledge/parser/`
- [ ] T008 [P] [US1] Implement `TC-Q08-01` fidelity chunking test covering all 5 QA doc types (including circular `$ref` OpenAPI and multi-table SQL DDL) in `qualityos-knowledge/src/test/java/com/qualityos/knowledge/parser/QaDomainParsersTest.java`

---

## Phase 3: User Story 2 - Hybrid RRF Search, Metadata Filtering & Versioned Upsert (Priority: P1)

**Goal**: Hybrid FTS5/`tsvector` + vector RRF search, `docType`/`version`/`tag` filtering, SHA-256 skip-unchanged idempotency, atomic version replacement with zero ghost chunks, and explicit `LEXICAL_ONLY` degradation.
**Independent Test**: `TC-Q08-02`, `TC-Q08-03`, and `TC-Q08-06` pass.

- [ ] T009 [US2] Implement `QaKnowledgeServiceImpl` with: (1) auto-provisioned per-project KB `kb_qa_<projectId>`; (2) SHA-256 unchanged check (`0` embedding calls); (3) external `EmbeddingProvider` call strictly outside DB tx (atomic abort on failure); (4) short-tx atomic delete-old + insert-new replacement; (5) hybrid RRF search with `docType`/`version`/`tag` filters and explicit `degradedMode = LEXICAL_ONLY` fallback in `qualityos-knowledge/src/main/java/com/qualityos/knowledge/QaKnowledgeServiceImpl.java`
- [ ] T010 [P] [US2] Implement `TC-Q08-02` (15-doc fixture: exact `ERR_PAY_9001` Top-1, synonym Top-1, `docType=DEFECT_HISTORY` filter), `TC-Q08-03` (re-import 0 embedding calls, v2 "15 days" replaces v1 "7 days" with 0 ghost chunks, delete empties results), and `TC-Q08-06` (embedding failure aborts ingest cleanly + search returns `degradedMode=LEXICAL_ONLY`) in `qualityos-knowledge/src/test/java/com/qualityos/knowledge/QaKnowledgeHybridRagTest.java`

---

## Phase 4: User Story 3 - Prompt-Injection-Proof `search_qa_knowledge` Tool & REST API (Priority: P1)

**Goal**: Project-isolated `search_qa_knowledge` tool (`readOnly=true, parallelSafe=true`), `/api/v1/knowledge/*` REST APIs, and `mode: qa` + Q03 integration.
**Independent Test**: `TC-Q08-04` and `TC-Q08-05` pass.

- [ ] T011 [US3] Add `search_qa_knowledge` tool (`@ToolAttributes(readOnly = true, parallelSafe = true)`, reading `projectId` strictly from `ProjectContextHolder.current()`, capping `topK` & snippet length) to `qualityos-knowledge/src/main/java/com/qualityos/knowledge/KnowledgeTools.java` and wire `QaKnowledgeService` in `qualityos-boot`
- [ ] T012 [US3] Add `POST/GET/DELETE /api/v1/knowledge/documents` and `POST /api/v1/knowledge/search` scoped to active `ProjectContext` and token authorization in `qualityos-web/src/main/java/com/qualityos/web/api/KnowledgeApiController.java`
- [ ] T013 [P] [US3] Implement `TC-Q08-04` (cross-project isolation `order` vs `payment` -> 0 leaked hits, unauthorized token -> 403) and `TC-Q08-05` (`mode: qa` Agent calls `search_qa_knowledge`, cites `sourceKey` in Q03 structured output with 0 implicit memory reads/writes) in `qualityos-boot/src/test/java/com/qualityos/boot/knowledge/QaKnowledgeIsolationAndReactTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [ ] T014 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across `TC-Q08-01`..`06`, 063 regressions, `ArchitectureTest`, `ToolAttributesClassificationTest`, and `ToolSandboxWiringTest`
- [ ] T015 Write `specs/073-qa-knowledge-rag/acceptance-report.md` and check `[x]` for Q08 in `docs/requirements/qualityos/README.md`

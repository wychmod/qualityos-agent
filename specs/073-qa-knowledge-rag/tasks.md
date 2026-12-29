# Tasks: QA Domain Knowledge Base & Hybrid RAG Enhancement (PRD-Q08)

**Input**: Design documents from `specs/073-qa-knowledge-rag/`
**Prerequisites**: `plan.md`, `spec.md`, `research.md`, `data-model.md`, `contracts/qa-knowledge-api.md`

## Mandatory Execution Guardrails
- **ENHANCE** existing `qualityos-knowledge` & V23 tables — DO NOT recreate `knowledge_documents` / `knowledge_chunks`.
- Flyway version is **V29** (`V29__qa_knowledge_domain_rag.sql`, strictly before Q07 `V30`).
- Use exact annotation `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)` (NOT `parallelSafe`).
- Create dedicated `QaKnowledgeApiController` (`@RequestMapping("/api/v1/knowledge")`) — do NOT mix into `KnowledgeApiController` (`/api/v1/knowledge-bases`).
- Keep `qualityos-core` zero-dependency on `qualityos-knowledge`; verify `ToolAttributesClassificationTest`, `ToolSandboxWiringTest`, and `KnowledgeToolsTest`.
- Perform external single-item `EmbeddingProvider.embed(String)` calls OUTSIDE DB transactions; serialize concurrent upserts with per-key `ReentrantLock` (zero `synchronized` around HTTP/DB I/O).
- `search_qa_knowledge` MUST read `projectId` exclusively from `ProjectContextHolder.current()`.
- Run `mvn -B spotless:apply && mvn -B clean verify` from repo root.

---

## Phase 1: Foundational Contracts & V29 Migration

- [x] T001 [P] Create `QaDocType`, `QaDocumentIngestRequest`, `QaDocumentIngestResult`, `QaKnowledgeSearchRequest`, `QaKnowledgeHit`, `QaKnowledgeSearchResult`, and `QaKnowledgeService` port in `qualityos-core/src/main/java/com/qualityos/core/knowledge/`; declare managed `org.yaml:snakeyaml` (or `jackson-dataformat-yaml`, no `<version>`) in `qualityos-knowledge/pom.xml`
- [x] T002 Create dual-track Flyway migrations extending V23 tables (and narrowing `uk_knowledge_documents_kb_sha256` to `WHERE source_key IS NULL`) in `qualityos-storage/src/main/resources/db/migration/sqlite/V29__qa_knowledge_domain_rag.sql` and `qualityos-storage/src/main/resources/db/migration/postgresql/V29__qa_knowledge_domain_rag.sql`
- [x] T003 Update `KnowledgeBaseEntity`, `KnowledgeDocumentEntity`, `KnowledgeChunkEntity`, and `JdbcKnowledgeChunkStore` to persist & **SQL WHERE pre-filter** (`c.project_id = ?`, optional `c.doc_type = ?`, `c.version = ?` BEFORE `LIMIT topK`) while keeping all 063 queries backward-compatible in `qualityos-storage/src/main/java/com/qualityos/storage/knowledge/`
- [x] T004 [P] Add V29 migration test verifying V23 backfill defaults, partial `uk_knowledge_documents_kb_sha256`, and `(project_id, source_key)` uniqueness in `qualityos-storage/src/test/java/com/qualityos/storage/knowledge/MigrationV29QaKnowledgeTest.java`

---

## Phase 2: User Story 1 - Five QA Structure-Aware Parsers & Chunkers (Priority: P1) 🎯 MVP

**Goal**: Fidelity chunking for `PRD_MARKDOWN`, `OPENAPI_SPEC` (with cycle-safe `$ref` expansion), `SQL_DDL`, `DEFECT_HISTORY`, and `CODE_SUMMARY`.
**Independent Test**: `TC-Q08-01` passes.

- [x] T005 [P] [US1] Implement `OpenApiSpecParser` chunking per `path + method` with YAML `SafeConstructor` + strict `LoaderOptions` + 5 MiB cap, recursive cycle-safe `#/components/schemas/*` `$ref` inlining, and zero mid-object truncation in `qualityos-knowledge/src/main/java/com/qualityos/knowledge/parser/OpenApiSpecParser.java`
- [x] T006 [P] [US1] Implement `SqlDdlParser` chunking per full `CREATE TABLE` statement preserving table name, PK/FK, and column comments in `qualityos-knowledge/src/main/java/com/qualityos/knowledge/parser/SqlDdlParser.java`
- [x] T007 [P] [US1] Implement `DefectHistoryParser` (with YAML `SafeConstructor` + strict `LoaderOptions` + 5 MiB cap) and `CodeSummaryParser` plus `QaDocumentChunkerRouter` (routing `PRD_MARKDOWN` with H1–H3 breadcrumbs via `MarkdownAwareChunker`) in `qualityos-knowledge/src/main/java/com/qualityos/knowledge/parser/`
- [x] T008 [P] [US1] Implement `TC-Q08-01` fidelity chunking test covering all 5 QA doc types (including circular `$ref` OpenAPI and multi-table SQL DDL) in `qualityos-knowledge/src/test/java/com/qualityos/knowledge/parser/QaDomainParsersTest.java`

---

## Phase 3: User Story 2 - Hybrid RRF Search, Metadata Filtering & Versioned Upsert (Priority: P1)

**Goal**: Hybrid FTS5/`tsvector` + vector RRF search, SQL WHERE `docType`/`version` pre-filtering + `tag` filter, SHA-256 skip-unchanged idempotency, atomic version replacement with zero ghost chunks/orphaned embeddings, and explicit `LEXICAL_ONLY` degradation.
**Independent Test**: `TC-Q08-02`, `TC-Q08-03`, and `TC-Q08-06` pass.

- [x] T009 [US2] Implement `QaKnowledgeServiceImpl` with: (1) auto-provisioned per-project KB `kb_qa_<projectId>` AND active generation `kgen_qa_<projectId>` (`status='ACTIVE'`, `generation_no=1`, `active_generation_id='kgen_qa_<projectId>'`); (2) per-`(project_id, source_key)` `ReentrantLock` + SHA-256 unchanged check (`0` embedding calls); (3) external single-item `EmbeddingProvider.embed(String)` calls strictly outside DB tx (atomic abort on failure); (4) short-tx ordered deletion (`knowledge_embeddings` -> `knowledge_chunks` -> `knowledge_documents` -> `flush()`) + insert-new replacement; (5) SQL WHERE pre-filtered hybrid RRF search with explicit `degradedMode = LEXICAL_ONLY` fallback in `qualityos-knowledge/src/main/java/com/qualityos/knowledge/QaKnowledgeServiceImpl.java`
- [x] T010 [P] [US2] Implement `TC-Q08-02` (15-doc fixture: exact `ERR_PAY_9001` Top-1, synonym Top-1, `docType=DEFECT_HISTORY` SQL pre-filter), `TC-Q08-03` (re-import 0 embedding calls, v2 "15 days" replaces v1 "7 days" with 0 ghost chunks/orphaned embeddings, delete empties results), and `TC-Q08-06` (embedding failure aborts ingest cleanly + search returns `degradedMode=LEXICAL_ONLY`) in `qualityos-knowledge/src/test/java/com/qualityos/knowledge/QaKnowledgeHybridRagTest.java`

---

## Phase 4: User Story 3 - Prompt-Injection-Proof `search_qa_knowledge` Tool & REST API (Priority: P1)

**Goal**: Project-isolated `search_qa_knowledge` tool (`readOnly=true, parallelizable=true, sideEffectClass=SideEffectClass.READ_ONLY`), dedicated `/api/v1/knowledge/*` REST APIs, and `mode: qa` + Q03 integration.
**Independent Test**: `TC-Q08-04` and `TC-Q08-05` pass.

- [x] T011 [US3] Create dedicated `QaKnowledgeTools` (`search_qa_knowledge` annotated `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`, reading `projectId` strictly from `ProjectContextHolder.current()`, capping `topK` & snippet length, keeping 4-arg `KnowledgeTools` ctor intact), register in `ToolConfiguration`, exclude in `ToolBeanScanner`, add `"search_qa_knowledge"` rule to `ToolAuditArgumentMinimizer`, update `ToolSandboxWiringTest.EXEMPTIONS`, and add parallel read-only test in `qualityos-knowledge/src/test/java/com/qualityos/knowledge/KnowledgeToolsTest.java`
- [x] T012 [US3] Create dedicated `QaKnowledgeApiController` (`@RequestMapping("/api/v1/knowledge")`) exposing `POST/GET/DELETE /api/v1/knowledge/documents` (batch max 50, `DELETE` verifying `doc.projectId().equals(active.projectId())` -> `403`/`404`) and `POST /api/v1/knowledge/search` enforced by `AccessAuthorizer.requireAuthenticated` + `principal.permitsProject` in `qualityos-web/src/main/java/com/qualityos/web/api/QaKnowledgeApiController.java`
- [x] T013 [P] [US3] Implement `TC-Q08-04` (cross-project isolation `order` vs `payment` -> 0 leaked hits, unauthorized token -> 403) and `TC-Q08-05` (`mode: qa` Agent with `search_qa_knowledge` declared in `Profile.tools` calls `search_qa_knowledge`, cites `sourceKey` in Q03 structured output with 0 implicit memory reads/writes) in `qualityos-boot/src/test/java/com/qualityos/boot/knowledge/QaKnowledgeIsolationAndReactTest.java`

---

## Phase 5: Polish & Harness Sign-off (H1–H5)

- [x] T014 Run `mvn -B spotless:apply && mvn -B clean verify` from repo root and verify 0 failures across `TC-Q08-01`..`06`, 063 regressions, `ArchitectureTest`, `ToolAttributesClassificationTest`, and `ToolSandboxWiringTest`
- [x] T015 Write `specs/073-qa-knowledge-rag/acceptance-report.md` and check `[x]` for Q08 in `docs/requirements/qualityos/README.md`

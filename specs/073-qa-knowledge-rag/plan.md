# Implementation Plan: QA Domain Knowledge Base & Hybrid RAG Enhancement (PRD-Q08)

**Branch**: `073-qa-knowledge-rag` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

**Enhance the existing `qualityos-knowledge` module** (which already ships V23 tables `knowledge_bases`, `knowledge_index_generations`, `knowledge_documents`, `knowledge_chunks`, `knowledge_embeddings`, `knowledge_chunks_fts`, `LocalKnowledgeBackend`, `TwoStageIndexPipeline`, and `KnowledgeTools`) rather than duplicating it:
1. Add dual-track Flyway **V29** (`V29__qa_knowledge_domain_rag.sql`) adding `project_id`, `env`, `doc_type`, `source_key`, `version`, and `metadata_json` to V23 tables and replacing `uk_knowledge_documents_kb_sha256` with a partial unique index `WHERE source_key IS NULL`.
2. Add 4 QA structure-aware parsers (`OpenApiSpecParser`, `SqlDdlParser`, `DefectHistoryParser`, `CodeSummaryParser`) + enhanced H1–H3 breadcrumb `PrdMarkdownChunker` inside `qualityos-knowledge/src/main/java/com/qualityos/knowledge/parser/` (with explicit YAML `SafeConstructor` + strict `LoaderOptions` + 5 MiB payload cap).
3. Add project-scoped upsert-by-`(project_id, source_key)` idempotency (auto-provisioning BOTH `kb_qa_<projectId>` AND active generation `kgen_qa_<projectId>`; per-key `ReentrantLock`; calling existing single-item `EmbeddingProvider.embed(String)` strictly outside DB transactions; atomic short-tx deletion of `knowledge_embeddings` -> `knowledge_chunks` -> `knowledge_documents` -> `flush()` before inserts) and SQL WHERE pre-filtered RRF hybrid search with explicit `LEXICAL_ONLY` degradation reporting.
4. Register read-only parallelizable tool `search_qa_knowledge` (`@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`) via dedicated `QaKnowledgeTools` (keeping 4-arg `KnowledgeTools` ctor intact; binding `projectId` strictly from `ProjectContextHolder.current()`, updating `ToolConfiguration`, `ToolBeanScanner`, `ToolAuditArgumentMinimizer`, and `ToolSandboxWiringTest`), and create dedicated `QaKnowledgeApiController` (`@RequestMapping("/api/v1/knowledge")`, NOT inside `KnowledgeApiController` which maps `/api/v1/knowledge-bases`).

## Technical Context

- **Language/Version**: JDK 21
- **Primary Dependencies**: Existing `qualityos-knowledge` stack + managed `org.yaml:snakeyaml` (or `com.fasterxml.jackson.dataformat:jackson-dataformat-yaml`, **no `<version>`** — inherited from Spring Boot BOM in `qualityos-knowledge/pom.xml`), Spring JDBC/JPA, Flyway V29
- **Storage**: SQLite (`V23` + `V29`, FTS5 + BLOB cosine) & PostgreSQL (`V23` + `V29`, `tsvector` + `BYTEA`/`VectorIndexExtension`, zero `pgvector` required)
- **Testing**: JUnit 5, ArchUnit (`ArchitectureTest`), `ToolAttributesClassificationTest`, `ToolSandboxWiringTest`, `KnowledgeToolsTest`; `mvn -B clean verify`
- **Constraints**:
  - **DO NOT** recreate `knowledge_documents` or `knowledge_chunks` (they already exist in `V23__knowledge_base.sql`!)
  - Keep `qualityos-core` zero-dependency on `qualityos-knowledge`
  - Execute `EmbeddingProvider.embed(String)` OUTSIDE `@Transactional` DB transactions; NEVER hold `synchronized` around HTTP/DB calls (use per-key `ReentrantLock`)
  - `search_qa_knowledge` MUST NOT accept a trusted `projectId` argument from the LLM
  - `KnowledgeApiController` has class-level `@RequestMapping("/api/v1/knowledge-bases")`; MUST create separate `QaKnowledgeApiController` with `@RequestMapping("/api/v1/knowledge")`

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–IV. JDK 21 / ReAct / Spring AI / Provider | PASS | Reuses existing `EmbeddingProvider` & `LocalKnowledgeBackend` |
| V–VII. Tool / Audit / Sandbox | PASS | `search_qa_knowledge` annotated `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)` and passes `ToolSandboxWiringTest` |
| VIII. Dependency inversion | PASS | `QaDocType`, `QaKnowledgeService` interfaces live in `qualityos-core/knowledge`; implementations stay in `qualityos-knowledge` |
| IX. Demonstrable stories | PASS | `TC-Q08-01`..`06` plus all existing 063 tests green |

## Project Structure

```text
qualityos-core/src/main/java/com/qualityos/core/knowledge/
├── QaDocType.java                                      # NEW PRD_MARKDOWN, OPENAPI_SPEC, SQL_DDL, DEFECT_HISTORY, CODE_SUMMARY, GENERIC
├── QaDocumentIngestRequest.java / QaDocumentIngestResult.java # NEW
├── QaKnowledgeSearchRequest.java / QaKnowledgeHit.java # NEW (includes degradedMode, sourceKey, sectionPath, snippet)
└── QaKnowledgeService.java                             # NEW port (ingest, list, delete, search)

qualityos-knowledge/pom.xml                             # MODIFY: declare managed org.yaml:snakeyaml or jackson-dataformat-yaml (no <version>)
qualityos-knowledge/src/main/java/com/qualityos/knowledge/
├── parser/
│   ├── OpenApiSpecParser.java                          # NEW per-endpoint chunker + cycle-safe local $ref expander + SafeConstructor/LoaderOptions + 5 MiB cap
│   ├── SqlDdlParser.java                               # NEW per-CREATE-TABLE chunker preserving PK/FK/comments
│   ├── DefectHistoryParser.java                        # NEW structured JSON/YAML defect chunker (SafeConstructor/LoaderOptions + 5 MiB cap)
│   ├── CodeSummaryParser.java                          # NEW per-class/method/diff chunker
│   └── QaDocumentChunkerRouter.java                    # NEW dispatches by QaDocType (uses MarkdownAwareChunker for PRD_MARKDOWN)
├── QaKnowledgeServiceImpl.java                         # NEW auto-provisions kb_qa_<projectId> + ACTIVE kgen_qa_<projectId>, per-key ReentrantLock, embed(String) outside tx, ordered delete (embeddings->chunks->docs->flush), SQL pre-filtered RRF + LEXICAL_ONLY
└── QaKnowledgeTools.java                               # NEW dedicated @Tool search_qa_knowledge (@ToolAttributes(readOnly=true, parallelizable=true, sideEffectClass=SideEffectClass.READ_ONLY), ProjectContextHolder.current() only; keeps 4-arg KnowledgeTools ctor intact)

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V29__qa_knowledge_domain_rag.sql         # NEW ALTER V23 tables + drop/recreate uk_knowledge_documents_kb_sha256 WHERE source_key IS NULL
│   └── postgresql/V29__qa_knowledge_domain_rag.sql     # NEW ALTER V23 tables (ADD COLUMN IF NOT EXISTS) + partial unique indexes
└── java/com/qualityos/storage/knowledge/
    ├── KnowledgeBaseEntity.java / KnowledgeDocumentEntity.java / KnowledgeChunkEntity.java # MODIFY: add V29 columns
    └── JdbcKnowledgeChunkStore.java                    # MODIFY: SQL WHERE pre-filtered (c.project_id = ?, doc_type, version) FTS5/tsvector + cosine RRF queries

qualityos-web/src/main/java/com/qualityos/web/api/
└── QaKnowledgeApiController.java                       # NEW @RequestMapping("/api/v1/knowledge"): POST/GET/DELETE /documents (batch max 50) & POST /search (AccessAuthorizer + permitsProject)

qualityos-boot/src/main/java/com/qualityos/boot/tool/
├── ToolConfiguration.java / ToolBeanScanner.java       # MODIFY: register QaKnowledgeTools explicitly & exclude from auto-scan
└── ToolAuditArgumentMinimizer.java                     # MODIFY: add search_qa_knowledge argument minimization rule
```

## Ordinary-Model Execution Guardrails

1. **Read `V23__knowledge_base.sql` & `JdbcKnowledgeChunkStore.java` FIRST**: Reuse the existing FTS5 triggers and RRF helpers; note that `JdbcKnowledgeChunkStore` joins `knowledge_bases.active_generation_id`, so auto-provisioning `kb_qa_<projectId>` MUST ALSO insert `kgen_qa_<projectId>` (`status='ACTIVE'`, `generation_no=1`) and set `active_generation_id = 'kgen_qa_<projectId>'`.
2. **Keep ALL 063 tests green**: Default V29 columns to `project_id = 'default'`, `env = 'local'`, `doc_type = 'GENERIC'`, `version = '1'`, `metadata_json = '{}'` so existing `kb` CLI/REST/UI tests pass with zero modification.
3. **YAML Security & OpenAPI `$ref` cycle guard**: Always parse YAML with `SafeConstructor` + strict `LoaderOptions` (alias limit, nesting depth, max code points) + 5 MiB payload cap. Track `Set<String> resolvingRefs` per branch; emit `{"$circularRef": ref}` on cycle.
4. **Prompt-Injection Defense & Tool Wiring**: In `QaKnowledgeTools.searchQaKnowledge(...)`, do NOT declare a `projectId` `@ToolParam` — always read `ProjectContextHolder.current().projectId()`. Use `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`, update `ToolSandboxWiringTest.EXEMPTIONS` + `ToolAuditArgumentMinimizer`, and verify parallel read-only classification in `KnowledgeToolsTest`.
5. **SQL WHERE Pre-Filtering**: Apply `c.project_id = ?`, optional `c.doc_type = ?`, and `c.version = ?` inside SQL `WHERE` BEFORE `LIMIT topK` (never post-filter in Java after `LIMIT`).
6. **Verification**: `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.

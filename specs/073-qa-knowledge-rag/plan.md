# Implementation Plan: QA Domain Knowledge Base & Hybrid RAG Enhancement (PRD-Q08)

**Branch**: `073-qa-knowledge-rag` | **Date**: 2026-12-28 | **Spec**: [spec.md](./spec.md)

## Summary

**Enhance the existing `qualityos-knowledge` module** (which already ships V23 tables `knowledge_bases`, `knowledge_index_generations`, `knowledge_documents`, `knowledge_chunks`, `knowledge_embeddings`, `knowledge_chunks_fts`, `LocalKnowledgeBackend`, `TwoStageIndexPipeline`, and `KnowledgeTools`) rather than duplicating it:
1. Add dual-track Flyway **V30** (`V30__qa_knowledge_domain_rag.sql`) adding `project_id`, `env`, `doc_type`, `source_key`, `version`, and `metadata_json` to V23 tables.
2. Add 4 QA structure-aware parsers (`OpenApiSpecParser`, `SqlDdlParser`, `DefectHistoryParser`, `CodeSummaryParser`) + enhanced H1–H3 breadcrumb `PrdMarkdownChunker` inside `qualityos-knowledge/src/main/java/com/qualityos/knowledge/parser/`.
3. Add project-scoped upsert-by-`(project_id, source_key)` idempotency (external `EmbeddingProvider` HTTP calls strictly outside DB transactions; atomic swap on change; zero calls on identical SHA-256) and metadata-filtered RRF hybrid search with explicit `LEXICAL_ONLY` degradation reporting.
4. Register read-only parallel-safe tool `search_qa_knowledge` (binding `projectId` strictly from `ProjectContextHolder.current()`, ignoring any model parameter) and expose `/api/v1/knowledge/documents` & `/api/v1/knowledge/search` in `KnowledgeApiController`.

## Technical Context

- **Language/Version**: JDK 21
- **Primary Dependencies**: Existing `qualityos-knowledge` stack (Jackson JSON/YAML, SnakeYAML, Spring JDBC/JPA, Flyway V30) — **ZERO new external Maven dependencies**
- **Storage**: SQLite (`V23` + `V30`, FTS5 + BLOB cosine) & PostgreSQL (`V23` + `V30`, `tsvector` + vector/BLOB)
- **Testing**: JUnit 5, ArchUnit (`ArchitectureTest`), `ToolAttributesClassificationTest`, `ToolSandboxWiringTest`; `mvn -B clean verify`
- **Constraints**:
  - **DO NOT** recreate `knowledge_documents` or `knowledge_chunks` (they already exist in `V23__knowledge_base.sql`!)
  - Keep `qualityos-core` zero-dependency on `qualityos-knowledge`
  - Execute `EmbeddingProvider.embed(...)` OUTSIDE `@Transactional` DB transactions; NEVER hold `synchronized` around HTTP/DB calls
  - `search_qa_knowledge` MUST NOT accept a trusted `projectId` argument from the LLM

## Constitution Check

| Principle | Compliance | Notes |
| --- | --- | --- |
| I–IV. JDK 21 / ReAct / Spring AI / Provider | PASS | Reuses existing `EmbeddingProvider` & `LocalKnowledgeBackend` |
| V–VII. Tool / Audit / Sandbox | PASS | `search_qa_knowledge` annotated `@ToolAttributes(readOnly = true, parallelSafe = true)` and passes `ToolSandboxWiringTest` |
| VIII. Dependency inversion | PASS | `QaDocType`, `QaKnowledgeService` interfaces live in `qualityos-core/knowledge`; implementations stay in `qualityos-knowledge` |
| IX. Demonstrable stories | PASS | `TC-Q08-01`..`06` plus all existing 063 tests green |

## Project Structure

```text
qualityos-core/src/main/java/com/qualityos/core/knowledge/
├── QaDocType.java                                      # NEW PRD_MARKDOWN, OPENAPI_SPEC, SQL_DDL, DEFECT_HISTORY, CODE_SUMMARY, GENERIC
├── QaDocumentIngestRequest.java / QaDocumentIngestResult.java # NEW
├── QaKnowledgeSearchRequest.java / QaKnowledgeHit.java # NEW (includes degradedMode, sourceKey, sectionPath, snippet)
└── QaKnowledgeService.java                             # NEW port (ingest, list, delete, search)

qualityos-knowledge/src/main/java/com/qualityos/knowledge/
├── parser/
│   ├── OpenApiSpecParser.java                          # NEW per-endpoint chunker + cycle-safe local $ref expander
│   ├── SqlDdlParser.java                               # NEW per-CREATE-TABLE chunker preserving PK/FK/comments
│   ├── DefectHistoryParser.java                        # NEW structured JSON/YAML defect chunker
│   ├── CodeSummaryParser.java                          # NEW per-class/method/diff chunker
│   └── QaDocumentChunkerRouter.java                    # NEW dispatches by QaDocType (uses MarkdownAwareChunker for PRD_MARKDOWN)
├── QaKnowledgeServiceImpl.java                         # NEW project-scoped upsert, external embedding outside tx, RRF + metadata filter + LEXICAL_ONLY fallback
└── KnowledgeTools.java                                 # MODIFY: add @Tool search_qa_knowledge (readOnly=true, parallelSafe=true, ProjectContextHolder.current() only)

qualityos-storage/src/main/
├── resources/db/migration/
│   ├── sqlite/V30__qa_knowledge_domain_rag.sql         # NEW ALTER V23 tables + indexes
│   └── postgresql/V30__qa_knowledge_domain_rag.sql     # NEW ALTER V23 tables + indexes
└── java/com/qualityos/storage/knowledge/
    ├── KnowledgeBaseEntity.java / KnowledgeDocumentEntity.java / KnowledgeChunkEntity.java # MODIFY: add V30 columns
    └── JdbcKnowledgeChunkStore.java                    # MODIFY: project_id + doc_type/version/tag filtered FTS5/tsvector + cosine RRF queries

qualityos-web/src/main/java/com/qualityos/web/api/
└── KnowledgeApiController.java                         # MODIFY: add POST/GET/DELETE /api/v1/knowledge/documents & POST /api/v1/knowledge/search (project-scoped)
```

## Ordinary-Model Execution Guardrails

1. **Read `V23__knowledge_base.sql` & `JdbcKnowledgeChunkStore.java` FIRST**: Reuse the existing FTS5 triggers and RRF helpers rather than writing conflicting SQL or duplicate tables.
2. **Keep ALL 063 tests green**: Default V30 columns to `project_id = 'default'`, `env = 'local'`, `doc_type = 'GENERIC'`, `version = '1'`, `metadata_json = '{}'` so existing `kb` CLI/REST/UI tests pass with zero modification.
3. **OpenAPI `$ref` cycle guard**: Track `Set<String> resolvingRefs` per recursive expansion branch; if a `$ref` is already in `resolvingRefs`, return `{"$circularRef": ref}` so self-referential schemas never overflow the stack.
4. **Prompt-Injection Defense**: In `KnowledgeTools.searchQaKnowledge(...)`, do NOT declare a `projectId` `@ToolParam` — always read `ProjectContextHolder.current().projectId()`.
5. **Verification**: `mvn -B spotless:apply && mvn -B clean verify`.

## Complexity Tracking

No Constitution violations.

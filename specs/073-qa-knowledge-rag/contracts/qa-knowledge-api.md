# Interface Contracts: PRD-Q08 (`073-qa-knowledge-rag`)

## 1. Built-in Tool Contract (`search_qa_knowledge` in `QaKnowledgeTools`)
- Annotations: `@Tool(name = "search_qa_knowledge", description = "...")` + `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`
- Parameters (LLM-visible):
  - `String query` (required, non-blank)
  - `String docType` (optional: `PRD_MARKDOWN | OPENAPI_SPEC | SQL_DDL | DEFECT_HISTORY | CODE_SUMMARY`)
  - `String version` (optional)
  - `String tag` (optional)
  - `Integer topK` (optional, default 5, capped at 10)
- **Security invariant**: NO `projectId` parameter is accepted from the LLM — `projectId` is ALWAYS read from `ProjectContextHolder.current().projectId()`.
- Output: Bounded formatted text/JSON (each snippet capped at `qualityos.knowledge.qa.max-snippet-chars`, default 1200 chars) containing `sourceKey`, `docType`, `version`, `sectionPath`, `score`, `snippet`, and `degradedMode` (`NONE | LEXICAL_ONLY`).

## 2. QA Knowledge Management REST API (`QaKnowledgeApiController`, `@RequestMapping("/api/v1/knowledge")`, 5-field `ApiResponse`)
> All 4 endpoints enforce `AccessAuthorizer.requireAuthenticated(principal)` + `principal.permitsProject(active.projectId())` (`403` on unauthorized project).

### `POST /api/v1/knowledge/documents`
- Scoped to active `ProjectContext` (`project_id`); single document or batch `documents[]` (max **50** documents per batch, each payload capped at **5 MiB**).
- Request (single or batch `documents[]`):
  ```json
  {
    "sourceKey": "openapi/order-api.yaml",
    "docType": "OPENAPI_SPEC",
    "version": "2.1.0",
    "tags": ["order", "checkout"],
    "content": "openapi: 3.0.3\n..."
  }
  ```
- Response: `{ "docId": "...", "sourceKey": "...", "status": "INDEXED|SKIPPED_UNCHANGED|REPLACED|UPDATED", "chunkCount": 20, "sha256": "..." }`

### `GET /api/v1/knowledge/documents?docType=&version=&sourceKey=`
- Returns documents belonging ONLY to active `projectId`.

### `DELETE /api/v1/knowledge/documents/{docId}`
- Verifies `doc.projectId().equals(active.projectId())` (returns `403`/`404` if document belongs to another project); deletes `knowledge_embeddings` -> `knowledge_chunks` -> `knowledge_documents` (plus FTS5 via triggers) atomically.

### `POST /api/v1/knowledge/search`
- Request: `{ "query": "ERR_PAY_9001", "docType": "DEFECT_HISTORY", "version": null, "tag": null, "topK": 5 }`
- Response: `{ "projectId": "order", "degradedMode": "NONE|LEXICAL_ONLY", "hits": [ { "sourceKey": "...", "docType": "...", "version": "...", "sectionPath": "...", "score": 0.032, "snippet": "..." } ] }`

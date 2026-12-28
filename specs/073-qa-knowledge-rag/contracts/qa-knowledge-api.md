# Interface Contracts: PRD-Q08 (`073-qa-knowledge-rag`)

## 1. Built-in Tool Contract (`search_qa_knowledge`)
- Annotations: `@Tool(name = "search_qa_knowledge", description = "...")` + `@ToolAttributes(readOnly = true, parallelSafe = true)`
- Parameters (LLM-visible):
  - `String query` (required, non-blank)
  - `String docType` (optional: `PRD_MARKDOWN | OPENAPI_SPEC | SQL_DDL | DEFECT_HISTORY | CODE_SUMMARY`)
  - `String version` (optional)
  - `String tag` (optional)
  - `Integer topK` (optional, default 5, capped at 10)
- **Security invariant**: NO `projectId` parameter is accepted from the LLM — `projectId` is ALWAYS read from `ProjectContextHolder.current().projectId()`.
- Output: Bounded formatted text/JSON (each snippet capped at `qualityos.knowledge.qa.max-snippet-chars`, default 1200 chars) containing `sourceKey`, `docType`, `version`, `sectionPath`, `score`, `snippet`, and `degradedMode` (`NONE | LEXICAL_ONLY`).

## 2. QA Knowledge Management REST API (5-field `ApiResponse`)

### `POST /api/v1/knowledge/documents`
- Scoped to active `ProjectContext` (enforced by `Principal.permitsProject`; unauthorized token -> `403`).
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
- Response: `{ "docId": "...", "sourceKey": "...", "status": "INDEXED|SKIPPED_UNCHANGED|REPLACED", "chunkCount": 20, "sha256": "..." }`

### `GET /api/v1/knowledge/documents?docType=&version=&sourceKey=`
- Returns documents belonging ONLY to active `projectId`.

### `DELETE /api/v1/knowledge/documents/{docId}`
- Deletes document, chunks, embeddings, and FTS5 entries atomically; returns `403`/`404` if document belongs to another project.

### `POST /api/v1/knowledge/search`
- Request: `{ "query": "ERR_PAY_9001", "docType": "DEFECT_HISTORY", "version": null, "tag": null, "topK": 5 }`
- Response: `{ "projectId": "order", "degradedMode": "NONE|LEXICAL_ONLY", "hits": [ { "sourceKey": "...", "docType": "...", "version": "...", "sectionPath": "...", "score": 0.032, "snippet": "..." } ] }`

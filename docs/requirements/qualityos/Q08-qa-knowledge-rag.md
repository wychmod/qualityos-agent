# PRD-Q08：测开业务知识库与混合检索增强（`qualityos-knowledge`）

> **本 PRD 是干什么的**：在既有 **`qualityos-knowledge`（063 / Flyway V23）** 基础上增强测开专属解析、结构化切分与按项目隔离的混合检索（**BM25/FTS 关键词精确匹配 + 向量语义召回 + RRF 融合排序**），原生支持 **PRD/Markdown、OpenAPI/Swagger、SQL DDL Schema、代码 Diff/接口摘要、历史缺陷库** 五类测开资产，按 `(projectId, version)` 严格隔离，并通过内置只读工具 `search_qa_knowledge` 与独立 REST 管理 API（`QaKnowledgeApiController`）对外服务。

---

## 1. 背景与目标

- **为什么不能用通用聊天记忆替代**：测试业务资产（如接口文档字段枚举、核心业务状态机规则、历史线上 P0 缺陷复盘）必须是**显式录入、版本可控、按项目隔离、可精确溯源引用的知识库**，而不是对话里随缘提取的隐式记忆。
- **测开检索的特殊性**：测开查询经常包含**精确标识符**（如错误码 `ERR_ORDER_4091`、接口路径 `POST /v2/orders/cancel`、数据库字段名 `pay_status`），纯向量检索对精确符号召回差，因此必须采用 **关键词（BM25 / FTS）+ 向量相似度 + RRF 融合**的双路混合召回架构。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **知识库核心契约（`qualityos-core/knowledge`）与增强实现（`qualityos-knowledge`）**：
   - 依赖倒置：复用既有 `EmbeddingProvider`、`ChunkStore`、`KnowledgeBaseService`，在 `qualityos-core/knowledge/` 新增 `QaKnowledgeService`、`QaDocumentType` 与 `QaKnowledgeChunkingSpi` 契约，具体领域解析、切分与检索增强实现放在既有 `qualityos-knowledge/` 模块。
   - **5 类测开领域解析切分器（Structure-Aware Chunking）**：
     - `PRD_MARKDOWN`：按标题层级（H1–H3）语义切分，每块保留完整面包屑路径（如 `下单流程 > 优惠券校验 > 边界规则`）；
     - `OPENAPI_SPEC`：按 `path + method`（每个 API Endpoint 一块，自动内联展开关联的 `$ref` Request/Response Schema），**禁止机械按字符数截断 JSON/YAML**；
     - `SQL_DDL`：按 `CREATE TABLE` 完整建表语句切分，保留表名、主键、外键与列注释；
     - `DEFECT_HISTORY`：按缺陷单结构化切分（标题、根因、影响模块、复现条件、修复 Commit、预防规则）；
     - `CODE_SUMMARY`：按类/方法签名与变更摘要切分，附带文件路径与 Commit SHA。
2. **双路混合召回 + RRF 融合（Flyway V29，扩展既有 V23 表）**：
   - 通过 `ALTER TABLE` 扩展既有 V23 `knowledge_bases`（`project_id`、`env`）、`knowledge_documents`（增加 `project_id`、`doc_type`、`source_key`、`version`、`metadata_json`、`tags_json` 及部分唯一索引）与 `knowledge_chunks`（增加 `project_id`、`doc_type`、`source_key`、`version`、`metadata_json`、`tags_json`；`section_path` 复用既有 `heading_path` 列）；自动创建 `kb_qa_<projectId>` 时同步激活固定代次 `kgen_qa_<projectId>`（写入 `active_generation_id`）。`tags_json` 为规范化 JSON 数组，`tag` 过滤在 SQL WHERE 中对它做方言精确匹配，不与解析器元数据混用模糊 LIKE。
   - **存储双轨兼容（零强绑外部插件）**：
     - PostgreSQL 部署档：使用内置 `tsvector` 全文检索 + `BYTEA` 向量与 063 `VectorIndexExtension` SPI（兼容标准 PostgreSQL 16 CI，不强依赖 `pgvector` 扩展）；
     - SQLite 本地/CI 轻量档：使用 `FTS5` 关键词检索 + Java 内存/BLOB 余弦相似度兜底（无外部向量库也能 100% 跑通全流程与自动化测试）。
   - **RRF（Reciprocal Rank Fusion）**：融合两路召回排序，并在 SQL WHERE 层前置执行 `project_id`、`docType`、`version`、`tag` 元数据过滤；返回结果强制带 `sourceKey + sectionPath + score + snippet`，供 Agent 在生成用例或归因时**必须引用来源**。
3. **增量更新与幂等重索引**：
   - 同一 `(project_id, source_key)` 重新导入时按每键 `ReentrantLock` 串行并对比 `content_hash`：内容与 `docType/version/tags` 均未变直接幂等跳过（零 Embedding 费用）；内容未变但元数据变化时只短事务更新文档与分块的 `doc_type/version/tags_json/metadata_json`（零 Embedding 费用，返回 `UPDATED`）；内容变化在事务外算完新向量后，在短事务内按 `knowledge_embeddings -> knowledge_chunks -> knowledge_documents` 顺序原子替换并清理孤儿向量（绝不出现“新旧两版同时被召回导致规则打架”）。
4. **内置只读工具与管理 API**：
   - 新增内置只读并行安全工具 `search_qa_knowledge`（声明 `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`，强制从 `ProjectContextHolder.current()` 读取 `projectId`，**不信任模型入参里的 `projectId`**，从根源杜绝 Prompt 注入跨项目套取知识）。
   - 独立管理控制器 `QaKnowledgeApiController`（`@RequestMapping("/api/v1/knowledge")`，不破坏 063 `/api/v1/knowledge-bases`）：`POST /api/v1/knowledge/documents`、`GET /api/v1/knowledge/documents`、`DELETE /api/v1/knowledge/documents/{docId}`、`POST /api/v1/knowledge/search`。

### 2.2 本期明确不做（Out of Scope）

- 不做复杂扫描版 PDF OCR 引擎（PDF/Word 转 Markdown 可由前置文档工具或外部 MCP 完成）。
- 不强制引入独立第三方向量数据库（Milvus/Qdrant 等），保持与 QualityOS PostgreSQL/SQLite 双轨底座一致，通过 `ChunkStore` SPI 预留未来扩展。

---

## 3. 功能需求（FR）

- **FR-Q08-01（OpenAPI 结构化保真切分）**：导入包含 20 个接口与多处 `$ref` 的 OpenAPI 3.0 文档，每个接口切片必须完整包含其展开后的请求/响应字段与枚举值，无语法截断。
- **FR-Q08-02（跨项目零泄漏）**：项目 A 导入的业务知识在项目 B 的 `search_qa_knowledge` 工具和检索 API 中命中数严格为 0；模型尝试在工具参数伪造 `projectId=A` 被忽略或拒绝。
- **FR-Q08-03（双路混合召回优于单路）**：针对精确错误码/接口路径查询（关键词路）与同义业务描述查询（语义向量路），混合召回 Top-3 均可稳定命中目标文档块。
- **FR-Q08-04（版本覆盖无双影）**：同一 `source_key` 更新业务规则（例如“退货时限从 7 天改为 15 天”）后，检索只返回新版本“15 天”，旧版本“7 天”完全不可见。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态、架构与工具属性门禁

- [ ] `mvn -B clean verify` 全绿；`ArchitectureTest` 校验 `qualityos-core` 零依赖 `qualityos-knowledge`；`ToolAttributesClassificationTest` 与 `ToolSandboxWiringTest` 校验通过。

### H2 · 自动化验收用例矩阵（TC-Q08-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q08-01** | 5 类测开文档切分保真度单测 | 分别输入真实样例 PRD Markdown、含 `$ref` 的 OpenAPI 3.0 YAML、多表 SQL DDL、历史缺陷 JSON、代码 Diff 摘要：验证每类切片数、面包屑 `sectionPath`、OpenAPI `$ref` 展开完整性及无半截 JSON |
| **TC-Q08-02** | 混合召回（关键词 + 向量 + RRF）准确率夹具 | 使用确定性 Stub `EmbeddingProvider` + 真实 SQLite FTS5，准备 15 条含精确接口/错误码与近义业务描述的测试文档：① 查精确错误码 `ERR_PAY_9001` 命中 Top-1；② 查近义语义（无相同词）命中 Top-1；③ 按 `docType=DEFECT_HISTORY` 过滤只返缺陷类 |
| **TC-Q08-03** | 增量更新幂等与版本替换无双影 | 导入 `order-rules.md` v1（含“7天”），重复导入相同内容：`embedding` 调用增量 = 0；修改为 v2（含“15天”）重新导入：检索“退货时限”只返回“15天”，旧块 count = 0；删除文档后检索为空 |
| **TC-Q08-04** | 跨项目硬隔离与防 Prompt 注入 | 项目 `order` 与 `payment` 各导入敏感规则；在 `ProjectContext(payment, fat)` 下调用 `search_qa_knowledge`（即使查询词直指 `order` 专属关键词）：返回结果中 `order` 文档数 = 0；未授权令牌调管理 API 返回 403 |
| **TC-Q08-05** | 与 ReAct + QA 模式（Q02）联调集成 | 在 `mode=qa` 下运行用例生成任务，Mock 模型通过 `search_qa_knowledge` 检索到 OpenAPI 与历史缺陷，并在最终结构化输出（Q03）中引用对应 `sourceKey`，全过程无隐式记忆读写 |
| **TC-Q08-06** | Embedding 故障降级与上限保护 | 当外部 Embedding 服务超时/不可用时：① 导入按策略明确报错不写半残索引；② 检索可按配置显式降级为纯关键词召回并在返回元数据标明 `degradedMode=LEXICAL_ONLY`（不静默伪造分数） |

### H3 · 双轨迁移验证

- [ ] SQLite（含 FTS5 虚表与同步触发器）与 PostgreSQL（含 `tsvector` + `BYTEA`/`VectorIndexExtension`）双轨 `V29__qa_knowledge_domain_rag.sql` 均通过迁移测试。

### H4 · 全局红线核对

- [ ] 知识入库与 Embedding 网络调用一律在数据库事务外完成外部 HTTP I/O，再进短事务落切片，避免持锁阻塞虚拟线程。
- [ ] 检索结果进入上下文严格受 019 预算限制（支持单次返回 `topK` 与单块最大字符封顶）。

### H5 · 完成签收

- [ ] TC-Q08-01 ~ 06 全部自动化实跑全绿，输出 `acceptance-report.md` 并更新总索引。

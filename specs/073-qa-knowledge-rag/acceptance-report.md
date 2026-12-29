# 验收报告：PRD-Q08 测开业务知识库与混合检索（`073-qa-knowledge-rag`）

- **验收日期**：2026-12-30
- **对应 PRD**：`docs/requirements/qualityos/Q08-qa-knowledge-rag.md`
- **验收状态**：✅ 全量 `mvn -B clean verify` 全绿（Spotless / Checkstyle / 阿里 P3C / SpotBugs+FindSecBugs / ArchUnit 随反应器通过）
- **Flyway 迁移**：**V29**（`qa_knowledge_domain_rag`，SQLite / PostgreSQL 双轨）。只扩展 V23 的 `knowledge_bases` / `knowledge_documents` / `knowledge_chunks`，不新建这三张表
- **分支**：`wychmod/feat-073-qa-knowledge-rag`（从 `origin/main` 的 `b3f9117a` 拉出）
- **基线**：`origin/main` `b3f9117a`（Q06）为 **Surefire 2,605 + Failsafe 15 = 2,620**，skipped 4；本 Feature 净增 **12** 项，门禁落地后 **Surefire 2,617 + Failsafe 15 = 2,632**，skipped 仍是 4

> 计数口径：仓库根 `mvn -B clean verify` 于 **2026-12-30T03:18:24+08:00** 结束，`BUILD SUCCESS`，总耗时 05:31。测试数从 `qualityos-*/target/{surefire,failsafe}-reports/TEST-*.xml` 的 `tests` / `failures` / `errors` / `skipped` 属性汇总（383 个 XML，属性各自匹配，不依赖属性顺序）。

---

## 1. 门禁实跑结果

### 1.1 测试

命令（仓库根目录）：

```text
mvn -B clean verify
```

| 模块 | 报告 | tests | failures | errors | skipped |
| --- | --- | ---: | ---: | ---: | ---: |
| qualityos-core | surefire | 1026 | 0 | 0 | 0 |
| qualityos-tool | surefire | 425 | 0 | 0 | 1 |
| qualityos-web | surefire | 313 | 0 | 0 | 0 |
| qualityos-storage | surefire | 238 | 0 | 0 | 0 |
| qualityos-boot | surefire | 164 | 0 | 0 | 2 |
| qualityos-cli | surefire | 116 | 0 | 0 | 0 |
| qualityos-persona | surefire | 98 | 0 | 0 | 0 |
| qualityos-memory | surefire | 73 | 0 | 0 | 0 |
| qualityos-provider | surefire | 72 | 0 | 0 | 0 |
| qualityos-channel-cli | surefire | 57 | 0 | 0 | 0 |
| qualityos-knowledge | surefire | 35 | 0 | 0 | 0 |
| **Surefire 合计** | | **2,617** | **0** | **0** | **3** |
| qualityos-boot | failsafe | 15 | 0 | 0 | 1 |
| **Failsafe 合计** | | **15** | **0** | **0** | **1** |
| **总计** | | **2,632** | **0** | **0** | **4** |

相对 Q06 的模块差：storage **235 → 238**（+3，`MigrationV29QaKnowledgeTest`）、knowledge **28 → 35**（+3 `QaDomainParsersTest` + 3 `QaKnowledgeHybridRagTest` + 1 `KnowledgeToolsTest`）、boot surefire **162 → 164**（+2 `QaKnowledgeIsolationAndReactTest`）。其余模块与 Q06 相同。Failsafe 仍是 15。

Skipped 4 的构成与 Q06 相同，本 Feature 没有新增跳过：

- boot surefire 2 + failsafe 1：既有 3 条 PostgreSQL `assumeTrue`（本地无 PG 实库）。
- tool surefire 1：`DockerSandboxBackendIT` 整类跳过（本地无 Docker 守护进程）。

### 1.2 静态与架构门禁

同一轮 `mvn -B clean verify` 内：

| 关卡 | 结果 |
| --- | --- |
| Spotless / Checkstyle / 阿里 P3C（PMD 6.55） | 反应器 12 个模块全部 SUCCESS。未加 PMD 抑制 |
| SpotBugs（effort Max / threshold Low）+ Find Security Bugs | 各模块 `BugInstance size is 0`（boot 日志原文：`BugInstance size is 0` / `Error size is 0`） |
| ArchUnit | `com.qualityos.arch.ArchitectureTest` **4/4**，0 失败。`qualityos-core` 不 import `com.qualityos.knowledge` |
| OWASP dependency-check | 本地默认跳过（`Skipping dependency-check`），与既有门禁口径一致 |
| 工具属性 | `ToolAttributesClassificationTest` **4/4**；`ToolSandboxWiringTest` **2/2** |

**本 Feature 新增的 SpotBugs 定点抑制**（均带 `justification` 与撤销条件）：

| 位置 | 规则 | 理由 |
| --- | --- | --- |
| `JdbcKnowledgeChunkStore.sqliteKeyword` / `postgresKeyword` / `filteredChunks` | `SQL_INJECTION_SPRING_JDBC` | SQL 只追加 `QaSearchSql` 的固定占位片段，查询值全部经参数绑定。撤销条件：把项目、类型、版本或标签拼进 SQL 文本 |
| `QaKnowledgeTools` 构造器 | `EI_EXPOSE_REP2` | 注入的服务单例，本类不返回它。撤销条件：新增返回该字段的 getter |

`JdbcKnowledgeChunkStore.likeKeyword` 仍使用既有的 `term.toLowerCase(Locale.ROOT)`，本 Feature 没有改这一行。新代码的 ASCII 大小写走 `AsciiCase` 的字符循环。SHA-256 未变比较用 `MessageDigest.isEqual`，不用 `String.equals`。

---

## 2. Harness 用例落点（TC-Q08-01 ~ TC-Q08-06）

| 用例 | 验证目标 | 自动化测试落点 | 本轮结果 |
| --- | --- | --- | --- |
| **TC-Q08-01** | 五类文档按结构切块：OpenAPI 循环 `$ref`、整段 `CREATE TABLE`、缺陷 / 代码摘要 / PRD 面包屑 | `com.qualityos.knowledge.parser.QaDomainParsersTest`（`openApiInlinesUntilCircularRef`、`sqlKeepsWholeCreateTable`、`defectsCodeAndPrdStayWhole`） | ✅ PASS（`tests=3`） |
| **TC-Q08-02** | 15 篇夹具：精确符号 `ERR_PAY_9001` Top-1、同义词 Top-1、`DEFECT_HISTORY` 在 `LIMIT` 前过滤 | `QaKnowledgeHybridRagTest#hybridSearchRanksExpectedDocuments` | ✅ PASS |
| **TC-Q08-03** | 内容未变时 0 次嵌入；v2 替换 v1 后无残留块；删除后检索为空 | `QaKnowledgeHybridRagTest#reimportReplaceAndDelete` | ✅ PASS |
| **TC-Q08-04** | 项目 `order` 的文档对 `payment` 零泄漏；未授权主体 403 | `com.qualityos.boot.knowledge.QaKnowledgeIsolationAndReactTest#crossProjectSearchLeaksNothingAndUnauthorizedIsForbidden` | ✅ PASS |
| **TC-Q08-05** | `mode: qa` 调用 `search_qa_knowledge`，结构化输出引用 `sourceKey`，记忆行数不变 | `#qaAgentCitesSourceKeyWithoutMemory` | ✅ PASS（该类 `tests=2`，0 skipped） |
| **TC-Q08-06** | 嵌入失败中止入库且不留半行；检索显式 `LEXICAL_ONLY` | `QaKnowledgeHybridRagTest#embeddingFailureAbortsAndSearchDegrades` | ✅ PASS（该类 `tests=3`） |

`KnowledgeToolsTest` 为 `tests=7`（含 `searchQaKnowledgeIsParallelReadOnly`）。`MigrationV29QaKnowledgeTest` 为 `tests=3`。063 知识库回归随全量门禁一起跑过，knowledge 模块 35 项 0 失败。

### 逐条断言要点

- **TC-Q08-01**：OpenAPI 按 path + method 出完整 JSON 块。循环 `$ref` 写成 `{"$circularRef": ref}`，不递归爆栈。SQL 在注释和引号里的分号不截断语句。PRD 的 `sectionPath` 用 H1–H3 面包屑，不用切块器的起始偏移。
- **TC-Q08-02**：关键字与向量候选都在 SQL `WHERE` 里带上 `project_id`，以及可选的 `doc_type` / `version` / 标签，再 `LIMIT`。标签匹配 `metadata_json`，不在 Java 里后滤。
- **TC-Q08-03**：同一 `(project_id, source_key)` 用 `ReentrantLock`。SHA-256 不变则 `SKIPPED_UNCHANGED`，嵌入调用次数为 0。替换在同一事务里按 embeddings → chunks → documents 删除后再插入。
- **TC-Q08-04**：检索只读 `ProjectContextHolder.current()` 的 `projectId`，工具参数里没有 `projectId`。删除先确认文档属于当前项目，否则 403 / 404。控制器在 `enforced=false` 时仍调用 `principal.permitsProject`。
- **TC-Q08-05**：可选参数 `docType` / `version` / `tag` / `topK` 的 `@ToolParam(required = false)`。QA 模式不调用 `save_memory` / `recall_memory` / `search_memory`。`memory_entries` 行数不变。终态输出能通过 `qa.test_cases.v1`。
- **TC-Q08-06**：入库时嵌入抛错发生在 `replaceQaDocument` 之前，不留下半截文档。检索在 `fallback-to-lexical=true` 时返回 `degradedMode=LEXICAL_ONLY`。

---

## 3. V29 双轨迁移

| 轨道 | 文件 | 验证 |
| --- | --- | --- |
| SQLite | `db/migration/sqlite/V29__qa_knowledge_domain_rag.sql` | `MigrationV29QaKnowledgeTest#backfillDefaultsFromV23`、`#partialUniqueAndSourceKey`：先迁到 V23 再续到 V29。新列默认 `project_id='default'`、`env='local'`、`doc_type='GENERIC'`、`version='1'`、`metadata_json='{}'`。`uk_knowledge_documents_kb_sha256` 收成 `WHERE source_key IS NULL`。`(project_id, source_key)` 在 `source_key IS NOT NULL` 时唯一。SQLite 唯一冲突是 `DataAccessException`（`SQLITE_CONSTRAINT_UNIQUE`） |
| PostgreSQL | `db/migration/postgresql/V29__qa_knowledge_domain_rag.sql` | `#postgresqlScriptMatchesContract`：`ADD COLUMN IF NOT EXISTS`，标识列 `VARCHAR(64)`，`source_key VARCHAR(512)`，`version VARCHAR(64)`。本迁移没有新的 `Instant` 列，因此没有 `TIMESTAMPTZ`，也没有把时间写成 `BIGINT` |

`MigrationV29QaKnowledgeTest` 在全量 XML 中为 `tests=3`，`failures=0`，`errors=0`，`skipped=0`。

---

## 4. 关键实现与架构取舍

| 主题 | 决策 |
| --- | --- |
| **增强 V23，不重建表** | 领域记录 `KnowledgeBase` / `KnowledgeDocument` / `KnowledgeChunk` 不扩字段。QA 列落在 JPA 实体上。063 的 `toEntity` 写入上述默认值，让 NOT NULL 插入仍能通过 |
| **`core` 不依赖 `knowledge`** | 端口在 `com.qualityos.core.knowledge`（`QaKnowledgeService`、`QaDocType`、检索与入库请求）。实现 `QaKnowledgeServiceImpl` 在 `qualityos-knowledge`，由 boot 的 `KnowledgeConfiguration` 显式 `@Bean`，不标 `@Component`。`qualityos-web` 只依赖 core 端口 |
| **知识库自动开通** | 每个项目一套 `kb_qa_<projectId>` 与活动代 `kgen_qa_<projectId>`（`status=ACTIVE`，`generation_no=1`）。标识超过 64 字符时 `qaIdentifier` 拒绝，不静默截断。检索不调用 `ensureQaBase`，只读工具不写库 |
| **锁** | 项目级 `ReentrantLock` 只包住建库。随后按 `(projectId, sourceKey)` 再锁解析、嵌入与替换。嵌入调用在 `replaceQaDocument` 事务之外。没有用 `synchronized` 包住 HTTP 或 JDBC |
| **检索** | `topK` 默认 5、上限 10。片段上限 `qualityos.knowledge.qa.max-snippet-chars` 默认 1200。本地 RRF（k=60）。无嵌入提供者或嵌入失败且允许回退时，`degradedMode=LEXICAL_ONLY` |
| **工具** | `search_qa_knowledge` 注解是 `@ToolAttributes(readOnly = true, parallelizable = true, sideEffectClass = SideEffectClass.READ_ONLY)`。`KnowledgeTools` 的 4 参构造保留。`ToolConfiguration` 在 `knowledgeTools` 之后登记，`ToolBeanScanner` 排除该 Bean。审计规则对 query 做 `hash`，不落原文 |
| **REST** | 独立 `QaKnowledgeApiController`，`@RequestMapping("/api/v1/knowledge")`，不并进 `/api/v1/knowledge-bases`。先 `requireAuthenticated`，再 `ProjectScopeRequestSupport.reconcile`。批量上限 50，单篇 5 MiB。YAML 用 SnakeYAML `SafeConstructor` + 严格 `LoaderOptions` |
| **隔离口径** | 同一 `project_id` 的文档在各 `env` 间共享。对象级校验用活动上下文的 `env`，项目不一致则 403 |

---

## 5. 改动范围

### 新增

- `qualityos-core`：`knowledge/QaDocType`、`QaDocumentIngestRequest`、`QaDocumentIngestResult`、`QaKnowledgeSearchRequest`、`QaKnowledgeHit`、`QaKnowledgeSearchResult`、`QaKnowledgeDocumentView`、`QaKnowledgeService`、`QaChunkFilter`、`QaChunkMeta`、`QaStoredDocument`
- `qualityos-knowledge`：`QaKnowledgeProperties`、`QaKnowledgeServiceImpl`、`QaKnowledgeTools`、`QaRanker`，以及 `parser/` 下的 OpenAPI、SQL、缺陷、代码摘要、PRD 面包屑与 `BoundedYaml`
- `qualityos-storage`：双轨 `V29__qa_knowledge_domain_rag.sql`、`QaSearchSql`、`QaChunkInsert`、`MigrationV29QaKnowledgeTest`
- `qualityos-web`：`QaKnowledgeApiController` 与两个请求体
- 测试：`QaDomainParsersTest`、`QaKnowledgeHybridRagTest`、`QaKnowledgeIsolationAndReactTest`

### 修改（生产）

- `KnowledgeBaseEntity` / `KnowledgeDocumentEntity` / `KnowledgeChunkEntity` / `KnowledgeChunkRepository` / `JdbcKnowledgeChunkStore`
- `KnowledgeConfiguration`、`ToolConfiguration`、`application.yaml`（`qualityos.knowledge.qa.*`）
- `ToolAuditArgumentMinimizer`、`qualityos-knowledge/pom.xml`（版本由 Boot BOM 管理的 `org.yaml:snakeyaml`，无 `<version>`）

**未改**：`.specify/memory/constitution.md`、历史迁移 V1–V28、委派与沙箱实现、前端（本 Feature 无 UI）。`.specify/feature.json` 被 `.specify/.gitignore` 忽略，不入库。

---

## 6. 与 063 知识库的兼容

1. 既有三参 `keywordSearch` / `vectorSearch` 传入 `filter=null`，不追加 QA 条件。
2. 无 `source_key` 的 063 文档仍受 `(kb_id, sha256)` 部分唯一索引约束。带 `source_key` 的 QA 文档可以与它们共享同一个 SHA-256。
3. `KnowledgeTools` 的 4 参构造与 `retrieve_knowledge` 保持原样。`search_qa_knowledge` 是另一把工具。
4. 默认嵌入开关仍是 `qualityos.embedding.enabled=false`。QA 检索在没有向量时走词法路径，并标明 `LEXICAL_ONLY`。

---

## 7. 遗留项与说明

1. **PostgreSQL 未做实库回放**。V29 的 PostgreSQL 文件只做脚本同构断言，与既有 PG IT 一样。上线前应在 CI 的 PostgreSQL service 上跑完整 `V1→V29`。
2. **本机 skipped 4 不是 Q08 用例**。它们仍是 3 条无 PG 实库的 `assumeTrue` 和 1 条无 Docker 守护进程的沙箱 IT。
3. **长项目标识会被拒绝**。`kb_qa_` / `kgen_qa_` 加上 `projectId` 后若超过 64 字符，开通失败，避免两个项目截断后撞同一主键。
4. **同一项目跨环境共享文档**。隔离键是 `project_id`。换 `env` 不会再复制一份知识库。

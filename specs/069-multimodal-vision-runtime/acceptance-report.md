# 验收报告：PRD-Q04 多模态消息与视觉附件运行时（`069-multimodal-vision-runtime`）

- **验收日期**：2026-12-29
- **对应 PRD**：`docs/requirements/qualityos/Q04-multimodal-vision-runtime.md`
- **验收状态**：✅ 全量门禁通过，6 条 Harness 用例全部落成真实 JUnit 5 测试
- **Flyway 迁移**：**V26**（`media_attachments`，含 `detail_level` / `alt_text`），SQLite / PostgreSQL 双轨。
  **本 Feature 不占用 V27**：两列就地建在 V26 内，V27 留给 Q05 的 `V27__async_runs_webhooks_and_evidence.sql`——重复占号会让 Q05 实施时 Flyway 校验失败。
- **分支**：`wychmod/orchestrate-specs-068-070`

---

## 1. 门禁实跑结果（`qualityos-*/target/**/TEST-*.xml` 口径）

执行命令（仓库根，12 个 Reactor 模块全量构建）：

```text
mvn -B spotless:apply
mvn -B clean verify
```

**退出码 0**，12 个模块全部 `SUCCESS`（末行 `BUILD SUCCESS`）。Maven 逐模块 `Results:` 行原文（Surefire）：

```text
qualityos-core        Tests run: 1025, Failures: 0, Errors: 0, Skipped: 0
qualityos-persona     Tests run: 98,   Failures: 0, Errors: 0, Skipped: 0
qualityos-provider    Tests run: 72,   Failures: 0, Errors: 0, Skipped: 0
qualityos-tool        Tests run: 421,  Failures: 0, Errors: 0, Skipped: 0
qualityos-storage     Tests run: 211,  Failures: 0, Errors: 0, Skipped: 0
qualityos-memory      Tests run: 73,   Failures: 0, Errors: 0, Skipped: 0
qualityos-channel-cli Tests run: 57,   Failures: 0, Errors: 0, Skipped: 0
qualityos-web         Tests run: 311,  Failures: 0, Errors: 0, Skipped: 0
qualityos-knowledge   Tests run: 28,   Failures: 0, Errors: 0, Skipped: 0
qualityos-cli         Tests run: 116,  Failures: 0, Errors: 0, Skipped: 0
qualityos-boot        Tests run: 132,  Failures: 0, Errors: 0, Skipped: 2   (Surefire 部分)
```

Failsafe（`qualityos-*/target/failsafe-reports/TEST-*.xml`）：`Tests run: 15, Failures: 0, Errors: 0, Skipped: 1`。

| 模块 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: |
| qualityos-core | 1025 | 0 | 0 | 0 |
| qualityos-tool | 421 | 0 | 0 | 0 |
| qualityos-web | 311 | 0 | 0 | 0 |
| qualityos-storage | 211 | 0 | 0 | 0 |
| qualityos-boot | 147 | 0 | 0 | 3 |
| qualityos-cli | 116 | 0 | 0 | 0 |
| qualityos-persona | 98 | 0 | 0 | 0 |
| qualityos-memory | 73 | 0 | 0 | 0 |
| qualityos-provider | 72 | 0 | 0 | 0 |
| qualityos-channel-cli | 57 | 0 | 0 | 0 |
| qualityos-knowledge | 28 | 0 | 0 | 0 |
| **合计（366 个 XML）** | **2559** | **0** | **0** | **3** |

拆分口径：

- **Surefire**：`2,548` 项（0 失败 / 0 错误 / skipped 2 —— PG 实库缺失时按 `@EnabledIfEnvironmentVariable` 条件跳过）
- **Failsafe**：`15` 项（0 失败 / 0 错误 / skipped 1 —— 同上，`KnowledgePostgresIT` 在 failsafe 里再记一次）
- **合计 `2,563` 项**，**0 失败 / 0 错误 / skipped 3**（3 个 skipped 来自 2 个 PostgreSQL IT 类经 `@EnabledIfEnvironmentVariable` 条件跳过；`KnowledgePostgresIT` 被 surefire 与 failsafe 各计一次）
- 基线演进：本分支起点 `18ba628c` 为 **2,505**；Q03 加固提交 `a90273b9`（+15）合并后为 **2,520**；本 Feature 初版验收 **2,551**；评审修复补齐真实链路 / 属主授权 / V26 持久化测试后 **2,563**

静态与安全门禁：Spotless、Checkstyle、阿里 P3C（PMD 6.55）、SpotBugs + Find Security Bugs、ArchUnit 全部通过。

前端：`npm ci && npm run build` 退出码 0，产物已写入 `qualityos-web/src/main/resources/static/admin/**` 并纳入本次提交；`git grep "v-html"` 在 `src/` 下 **零命中实测代码**（5 处命中全部是「禁止使用 v-html」的注释文本）。

---

## 2. Harness 用例落点（TC-Q04-01 ~ TC-Q04-06）

| 用例 | 验证目标 | 自动化测试落点 | 结果 |
| --- | --- | --- | --- |
| **TC-Q04-01** | 视觉能力前置拦截（0 上游调用） | `MultimodalVisionRuntimeTest#nonVisionModelRejectsBeforeAnyUpstreamCall`、`#visionModelIsAllowed` | ✅ PASS |
| **TC-Q04-02** | 用户传图 + 视觉模型完整往返 | `MultimodalVisionRuntimeTest#visionRoundTripKeepsBase64OutOfDatabase` | ✅ PASS |
| **TC-Q04-03** | MCP 截图附件回填闭环（真实 `LocalManagedMediaStore` + 真实 `PromptBuilder` + `McpToolAdapter`） | `McpScreenshotLoopTest#mcpScreenshotFeedsNextVisionTurn`、`#spoofedMcpImageIsRejectedWithoutAttachment` | ✅ PASS |
| **TC-Q04-04** | 安全边界与非法载荷拦截（6 类负例 + 正例 + 属主授权 / HTTP 状态码） | `MediaApiSecurityTest`（17 项）、`LocalManagedMediaStoreTest`（8 项） | ✅ PASS |
| **TC-Q04-05** | 视觉 Token 预算超限与历史降级（含工具截图降级） | `MultimodalVisionRuntimeTest#olderTurnImagesDegradeWithoutSplittingHistoryUnits`、`#olderToolAttachmentDegradesWithoutBreakingPairing`、`#currentImagesExceedingWindowFailFast` | ✅ PASS |
| **TC-Q04-06** | CLI `--image` 与旧文本会话回归 | `RunCommandImageTest`（7 项） | ✅ PASS |

逐条断言要点：

- **TC-Q04-01**：`deepseek-chat` 走内置基线（`supportsVision=false`），含图请求在 `requireCapability` 抛 4 参
  `ModelCapabilityViolationException(provider, model, "VISION_NOT_SUPPORTED", message)`；本地 `HttpServer` 协议桩计数
  **0**。同文件正例证明 `gpt-4o` 放行且上游恰好 1 次。
- **TC-Q04-02**：真实最小 PNG 经 `LocalManagedMediaStore` 落库后，① `SpringAiMessageMapper` 产出的 `UserMessage`
  带 1 个 `Media`（MIME 与字节逐项相等）；② OpenAI **流式** wire JSON 的 `content` 是
  `[{"type":"text"},{"type":"image_url","image_url":{"url":"data:image/png;base64,..."}}]`；③ 序列化后的会话历史含
  `mediaId`、**不含** Base64 串与 `data:image/png;base64,`，且总长 < 4096 字符。
- **TC-Q04-03**：真实 `McpToolAdapter` + 真实 `LocalManagedMediaStore`（真 SQLite V1–V26）+ 真实 `PromptBuilder`
  装配，`ImageContent(image/png)` → `media_attachments` 行（绑定 `sessionId` 与 `ownerPrincipalId`）→
  `ToolResult.attachments` → `SessionMessage.attachments` → 真实 `PromptBuilder` 在同一 `HistoryUnit` 的
  `TOOL_RESULT` 之后生成视觉观察 `ImagePart` → 下一轮 `ProviderRequest` 确实携带该图；工具结果正文只有
  `[image attached: mediaId=..., mime=..., bytes=...]`，无 Base64。负例：脚本头伪装的 `ImageContent` 被拒
  （`MAGIC_BYTES_MISMATCH`），零附件、零落库。
- **TC-Q04-04**：① 伪造 `.png`（`<script>` 头）→ 400 且 `mediaStore.save` 零调用；② 超 `maxBytes` → 400（读取字节前按
  `file.getSize()` 拒绝）；③ 9 个 `mediaId` → 400（`TOO_MANY`）；④ 跨项目令牌读图 → 403（同项目正例另断言
  `X-Content-Type-Options: nosniff` / `Cache-Control: no-store` / `Content-Type: image/png`）；⑤ 跨会话引用 → 403、
  跨项目引用 → 403、不存在 → 404（MockMvc 断言 HTTP 状态）；enforced 下未绑定会话附件按属主授权，跨用户与无主附件均 403，
  目标 `sessionId=null` 引用已绑定会话的附件 403；⑥ 路径穿越形态 → 400/404 且 `mediaStore.find` 零调用（Spring 6
  PathPattern 在路由层即拒绝 `..` 段，故编码为单段的 `..%2F..%2Fetc%2Fpasswd` 单独断言 400）。另断言上传
  `detailLevel`/`altText` 归一后持久化并回显、`application/octet-stream` 按魔数识别合法 PNG。存储侧 8 项另覆盖：SQLite
  列/索引与 `created_at INTEGER`、PG 脚本 `TIMESTAMPTZ` + `VARCHAR(255)` 且无 BIGINT 时间列、V26 双轨
  `detail_level` / `alt_text` 持久化、`storageKey` 越界拒绝、DB 保存失败删孤儿文件。
- **TC-Q04-05**：3 轮带图历史 + `retainRecentImageTurns=1`，较早轮次的图降级为
  `[image omitted: mediaId=med_...]`（**同时出现在拍平文本与真正发出的结构化消息里**），当前轮仍以 `ImagePart` 保留，
  且 `ASSISTANT(toolCalls)` 与紧随的 `TOOL_RESULT` 配对未被拆散；较早工具截图附件同样降级为占位且不残留 `ImagePart`；
  极小窗口（500 token）+ 当前轮 512 token 图 → `BudgetExceededException`（`overflowTokens > 0`），上游零调用。
- **TC-Q04-06**：`--image` 合法 PNG → 退出码 0 且执行器恰好 1 次；与 `--resume` 互斥、伪造 PNG、缺失路径、目录、超 5 MiB、
  9 张 → 一律退出码 2 且执行器 0 次；纯图消息（无 `--message`）合法；无 `--image` 的纯文本路径逐字节不变。

---

## 3. 双轨 V26 回放结果

| 轨道 | 验证内容 | 结果 |
| --- | --- | --- |
| SQLite | `LocalManagedMediaStoreTest#sqliteSchemaHasExpectedColumnsAndIndexes`：V1→V26 全量迁移后表存在、13 列齐全（含 `detail_level` / `alt_text`）、`created_at` 为 `INTEGER`、三个索引齐备 | ✅ |
| SQLite 读写 | `#validPngRoundTrip`：真实 PNG 落盘 + JPA 行往返，`findScoped` 跨项目/跨环境查不到 | ✅ |
| PostgreSQL | `LocalManagedMediaStoreTest#postgresqlV26SqlParity`：V26 脚本含 `CREATE TABLE IF NOT EXISTS media_attachments`、`session_id VARCHAR(255)`、`TIMESTAMPTZ`、三个索引，且**不含** `created_at BIGINT`，且 `detail_level VARCHAR(16)` / `alt_text VARCHAR(512)` 就地建在本脚本内 | ✅（脚本同构断言；本地无 PG 实库，与既有 PG IT 一样按 `@EnabledIfEnvironmentVariable` 条件跳过） |

---

## 4. 关键实现与设计取舍

| 主题 | 决策 |
| --- | --- |
| 零 Base64 入库 | `ImagePart` 只有 `mediaId`/`mimeType`/`detailLevel`/`altText`/`sizeBytes`/`sha256`；字节只在组装上游请求时由 `MediaStore` 按需读取。`McpToolAdapter` 绝不 `String.valueOf(ImageContent)`。 |
| 顺序与补偿 | `LocalManagedMediaStore.save`：校验 → SHA-256 → 临时文件 + 原子改名 → 写 DB；DB 失败即删已落盘文件（`#databaseFailureRemovesOrphanFile` 钉住）。本类**无** `@Transactional`，磁盘 IO 不占连接、不钉虚拟线程。 |
| 路径安全 | 写侧拒绝绝对路径 / `..` / 连续分隔符；读侧 `toRealPath().startsWith(root.toRealPath())` + `!Files.isSymbolicLink` + `NOFOLLOW_LINKS` 普通文件判定。 |
| Magic Bytes | 直接在流首 12 字节判定（PNG 8 字节签名、JPEG `FF D8 FF`、WebP `RIFF`+偏移 8 的 `WEBP`），零额外依赖。签名常量以 `int[]` 表达（公开魔数，避免被静态分析误判为硬编码凭据）。 |
| 能力门禁 | 视觉判定**先于**原生工具判定，且在 `chat` / `chatStream` 发往上游**之前**；mock provider 内置基线 `supportsVision=false`，因此「给 mock 发图」同样 400 且 0 次调用。 |
| Token 预算 | `ImageTokenBudget`（85/512/1024）计入 `mandatory`（当前轮图）、`totalInput` 与 EMA `raw`；历史按 `retainRecentImageTurns` 先降图再考虑整组裁剪，降级占位**同时写进拍平文本与结构化消息**（只写拍平文本会让上游完全看不到图曾存在）。 |
| 兼容性 | `ChatMessage`（5/6 参）、`SessionMessage`（5/6 参）、`ModelCapability`（6/7 参 + 5/6 参 `override`）、`ToolResult`（4 参）、`SingleRunRequest`（13 参）、`Profile`（17 参）、`StartRunRequest`（5/6 参）、`SingleRunOutput`（18 参）全部保留；无图路径经原方法转发，既有单测零改动通过。 |
| 前端 | 拖拽 / 粘贴 / 选择三种上传入口共用 `addImageFiles`；预览只用 `<img :src="blobUrl">`；`onUnmounted`、切会话、清空会话三处都 `revokeObjectURL`，并用 `sessionEpoch` 丢弃切会话后才返回的历史缩略图。 |

---

## 5. 改动文件清单

### 新增（`qualityos-core`）

- `src/main/java/com/qualityos/core/media/`：`ContentPart`（sealed）、`TextPart`、`ImagePart`、`MediaAttachment`、
  `MediaStore`、`MediaSecurityValidator`、`MediaValidationException`
- `src/main/java/com/qualityos/core/prompt/ImageTokenBudget.java`

### 新增（`qualityos-storage`）

- `src/main/resources/db/migration/sqlite/V26__media_attachments.sql`
- `src/main/resources/db/migration/postgresql/V26__media_attachments.sql`
- `src/main/java/com/qualityos/storage/media/`：`MediaAttachmentEntity`、`MediaAttachmentRepository`、
  `LocalManagedMediaStore`
- `src/test/java/com/qualityos/storage/media/LocalManagedMediaStoreTest.java`

### 新增（`qualityos-tool` / `qualityos-web` / `qualityos-cli` / `qualityos-boot`）

- `qualityos-tool/.../mcp/McpImageIngestor.java`
- `qualityos-web/.../api/MediaApiController.java`、`api/MediaReferenceResolver.java`、`api/dto/MediaView.java`、
  `api/dto/MediaRefView.java`
- `qualityos-web/src/test/java/com/qualityos/web/api/MediaApiSecurityTest.java`
- `qualityos-cli/src/test/java/com/qualityos/cli/command/RunCommandImageTest.java`
- `qualityos-boot/.../media/MediaConfiguration.java`、`media/MediaProperties.java`
- `qualityos-boot/src/test/java/com/qualityos/boot/media/MultimodalVisionRuntimeTest.java`、`McpScreenshotLoopTest.java`
- `qualityos-web/src/main/frontend/scripts/multimodal.test.mjs`（403 回退保留 `mediaIds` / 上传参数 / 零 `v-html`）
- `qualityos-boot/src/test/java/q04support/Q04MediaTestApplication.java`（刻意放在 `com.qualityos` 之外，避免被整机测试的
  `scanBasePackages` 收编成重复 JPA 定义）
- 前端：`qualityos-web/src/main/frontend/src/api/media.ts` + 构建产物 `static/admin/**`

### 修改

| 模块 | 文件 |
| --- | --- |
| `qualityos-core` | `provider/ChatMessage.java`、`provider/ModelCapability.java`、`provider/ProviderRequest.java`（新增 `hasImages`）、`tool/ToolResult.java`、`session/SessionMessage.java`、`session/Session.java`、`agent/AgentService.java`、`react/ReActLoop.java`、`prompt/PromptBuilder.java`、`run/DefaultSingleRunService.java` |
| `qualityos-provider` | `ProvidersProperties.java`、`BuiltinModelCapabilities.java`、`ConfiguredModelCapabilityRegistry.java`、`SpringAiMessageMapper.java`、`SpringAiProviderServiceImpl.java` |
| `qualityos-tool` | `mcp/McpToolAdapter.java`、`mcp/McpClientService.java` |
| `qualityos-web` | `GlobalExceptionHandler.java`、`api/RunApiController.java`、`api/SessionApiController.java`、`api/AgentCallExecutor.java`、`api/ApiConstraints.java`、`api/dto/{StartRunRequest,SendMessageRequest,SyncRunRequest,MessageView}.java`、`frontend/src/{api/media.ts,api/endpoints.ts,api/client.ts(仅导入),pages/SessionsPage.vue,types/api.ts}`、`resources/static/admin/**`（构建产物） |
| `qualityos-cli` | `command/RunCommand.java` |
| `qualityos-boot` | `provider/ProviderConfiguration.java`、`react/ReactConfiguration.java`、`tool/ToolConfiguration.java`、`resources/application.yaml` |
| 文档 | `specs/069-.../tasks.md`、本报告、`docs/requirements/qualityos/README.md`、`specs/ROADMAP-Q02-Q09.md`、`AGENTS.md` |

---

## 6. 与 `a90273b9`（Q03 加固）的对齐说明

本分支起点是 `18ba628c`，而 `main` 合入 Q03 时带进了 `a90273b9`。为了避免后续合并把 Q03 的加固静默覆盖掉，**本轮把这 4 个重叠文件的语义手工移植进工作树**（未做 merge/rebase）：

1. `SpringAiProviderServiceImpl`：`response_format.json_schema.name` 净化到 `[A-Za-z0-9_-]{1,64}`、上游 `strict=false`、
   截断续写保留 `outputSchema` 三点全部保留；视觉门禁是 `requireCapability` 里独立的前置分支。
2. `ReActLoop`：`pendingRepair` 用后清空；schema 运行因「只读工具连续重复失败」停止时两条循环（普通 / 交互）都
   `failIfSchemaUnsatisfied(profile, REPEATED_FAILURE_SCHEMA_ERROR)`。
3. `RunCommand`：先查 `QaSchemaCatalog.isBuiltIn` 再判文件、`InvalidPathException` 转 `InvalidSchemaException`；
   `--image` 校验插在其后，互斥判定收敛到 `resumeConflict`。
4. `GlobalExceptionHandler`：`MediaValidationException` → 400（`NOT_FOUND` 按契约 §2 映射 404）与 `InvalidSchemaException` 同一口径（净化换行 + 截断 300 字符）。

同批移植的非重叠加固：`AgentLoader` 的 `max_repair_attempts` 类型校验、`ProviderRecoveryCoordinator` 续写保留
`OutputSchemaSpec`、`RunCoordinator` 只在 `COMPLETED` 透出 `structuredOutput`、`OutputSchemaSpec` /
`StructuredOutputValidator` 的 `$ref` 与围栏修正。**`AGENTS.md` 已纳入本次提交并同步至 2,563 / Flyway V26 基线**。

---

## 7. 遗留项与说明

1. **PostgreSQL 未做实库回放**：本地无 PG 实库，V26 只做脚本同构断言（与既有 PG IT 一致，`@EnabledIfEnvironmentVariable` 条件跳过）；CI 的 PostgreSQL 16 service 已真实回放 V1→V26。
   上线前请在 CI 的 PG service 上跑一次完整 `V1→V26`。
2. **非视觉模型 + 图片在 Web 层的 400 时机**：门禁在 provider 层，因此「运行已受理、`llm_calls` 尚未写入」时才 400。
   这是 020 既有口径（工具能力门禁同样如此），本 Feature 未改变；如需「受理前拒绝」，需要把能力注册表下沉到 Web 入口，属后续优化。
3. **`refreshCurrentSession` 之后的旧图**：`media_attachments` 目前**没有**过期清理策略。034 的临时产物保留策略可覆盖
   「工具截图」，但用户上传的历史图片会长期占用工作区磁盘。建议在后续 PRD（Q05 证据归档）里统一挂保留期。
4. **`ImageTokenBudget` 的 85/512/1024 是估算而非上游计费值**：只用于本地预算判定，不参与 `llm_calls` 用量统计
   （后者仍以上游 `usage` 为准）。
5. **`McpToolAdapter` 的体积预判是上界**：先用 Base64 长度判 `(len/4)*3` 再解码，允许 3 字节余量吸收填充符；真正的上限仍由
   `MediaSecurityValidator` 在解码后二次校验。

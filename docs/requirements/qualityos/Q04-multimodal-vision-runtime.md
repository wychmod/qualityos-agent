# PRD-Q04：多模态消息与视觉附件运行时（Vision）

> **本 PRD 是干什么的**：打通 `qualityos-agent` 对**图像、UI 截图、DOM 对比图和移动端画面**的端到端理解能力。升级 `ChatMessage` 和 `ToolResult` 以原生承载多模态内容块（文本 + 图片附件），在 `ModelCapability` 中增加视觉能力前置门禁（防止给纯文本模型发图浪费调用或报错），将图片纳入上下文 Token 预算与安全体积限制，并在保留的 Vue 调试控制台支持图片上传与渲染预览——为后续 UI 自动化视觉断言、Canvas/小程序测试、Playwright 失败截图归因奠定底层能力。

---

## 1. 背景与目标

- **现状缺口**：当前 `ChatMessage.content` 和 `ToolResult` 均为纯 `String`，`ModelCapability` 也没有 `supportsVision` 标记。当 Playwright MCP 返回一张页面报错截图、或测开同学上传一张 UI 样式错位图要求分析时，引擎完全无法把图像交给多模态模型（如 GPT-4o / Gemini / Qwen-VL / Claude Vision）。
- **核心设计约束**：既要支持视觉输入，又要防止大 Base64 图片把 SQLite `sessions.messages_json` 和 JVM 内存撑爆——因此图片二进制数据**严禁直接大块塞进消息正文表**，必须通过受管媒体/产物引用落盘，只在组装上游请求时按需流式编码或传安全引用。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **多模态消息与附件抽象（`qualityos-core`）**：
   - 新增密封接口 `ContentPart`：`TextPart(String text)` 与 `ImagePart(String mediaId, String mimeType, String detailLevel, String altText, long sizeBytes, String sha256)`。
   - `ChatMessage` 与 `SessionMessage` 保留旧纯文本便捷工厂方法（100% 向后兼容既有会话与测试），新增多模态 `parts` 字段；`ToolResult` 支持可选 `List<MediaAttachment> attachments`（如 MCP 工具返回的 `image/png` 内容块自动落为受管附件并挂到 `ToolResult`）。
   - `ModelCapability` 新增 `boolean supportsVision`；`ConfiguredModelCapabilityRegistry` 同步补齐主流多模态模型基线。
2. **视觉前置能力门禁与预算估算**：
   - 在 `SpringAiProviderServiceImpl.requireCapability(...)` 调用上游前，若请求中含任意 `ImagePart` 且目标模型 `supportsVision == false`，直接抛出 4 参 `ModelCapabilityViolationException(provider, model, "VISION_NOT_SUPPORTED", message)`（上游调用 0 次、Web 400 五字段信封），绝不静默丢图假装看懂。
   - `PromptBuilder`（019 预算器）将每张图片的等效 Token（按 `detailLevel = low | auto | high` 或配置基线）计入 `mandatory`、`totalInput` 与 EMA 校准 `raw` 估算，防止超窗口；历史较早轮次的图片在历史裁剪阶段优先按“占位描述 + mediaId”降级，保留最近 N 轮原图。
3. **受管媒体存储与安全约束（Flyway V26）**：
   - 新增表 `media_attachments`（`media_id`、`project_id`、`env`、`session_id`、`run_id`、`owner_principal_id`、`mime_type`、`size_bytes`、`sha256`、`storage_key`、`created_at`；PostgreSQL 时间列为 `TIMESTAMPTZ`、`session_id` 为 `VARCHAR(255)`）。
   - 硬安全校验：仅放行白名单 MIME（`image/png`、`image/jpeg`、`image/webp`），单图体积上限可配置（默认 5 MiB），单次请求图片数上限默认 8 张；按 Magic Bytes 校验真实文件头（防伪造后缀），禁止透传任意外网 URL 让模型或服务端做 SSRF 抓取（仅接收已上传或已校验受管附件，外链拉取必须过 `Sandbox.enforce(HTTP_REQUEST)`）。
4. **Provider 协议翻译 & MCP 图片透传**：
   - `SpringAiMessageMapper` 将 `TextPart + ImagePart` 准确翻译为 OpenAI 兼容 / DashScope 多模态消息（`Media`）。
   - `McpToolAdapter` 支持解析 MCP `CallToolResult` 中的 `ImageContent`（如 `@playwright/mcp` 的 `browser_take_screenshot`），自动登记为 `media_attachments` 并在本轮模型调用中作为视觉证据回填。
5. **REST API、CLI 与 Vue 调试台适配**：
   - 新增媒体上传/只读预览接口 `POST /api/v1/media`、`GET /api/v1/media/{mediaId}`（严格校验项目归属与会话归属，防跨项目/跨会话窃图）。
   - `qos-agent run --image <path>` 支持 CLI 传入本地图片（校验路径安全与 MIME）。
   - Vue 调试控制台消息输入框支持拖拽/粘贴截图上传，助手消息与工具结果区支持安全缩略图展示（沿用零 `v-html` 安全规范）。

### 2.2 本期明确不做（Out of Scope）

- 不做原生视频/音频流式解码（视频录屏作为 Q05 证据归档，抽帧由外部 MCP 工具完成再传图片）。
- 不做图像生成工具。

---

## 3. 功能需求（FR）

- **FR-Q04-01（旧会话 100% 兼容）**：V26 上线后，既有纯文本 `sessions.messages_json` 读取、摘要、续聊与审计查询行为零破坏。
- **FR-Q04-02（图文零污染大表）**：`sessions.messages_json` 与 `tool_invocations.result_json` 仅存轻量 `mediaId` 元数据引用，不存 MB 级 Base64 原文。
- **FR-Q04-03（MCP 截图无缝入脑）**：当 MCP 工具（如模拟 Playwright 截图工具）返回 `ImageContent` 时，Agent 下一轮 ReAct 自动将截图发给视觉模型进行判断。
- **FR-Q04-04（严格鉴权与文件头检验）**：非法 MIME、伪装成 PNG 的脚本文件、超体积图片一律 400 拒绝；跨项目/跨会话访问 `GET /api/v1/media/{mediaId}` 一律 403/404。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态、架构与安全检查

- [ ] `mvn -B clean verify` 全绿；无新增 `v-html` 前端 XSS 风险；文件读盘使用流式 SHA-256（遵循 025 纪律防 OOM）。

### H2 · 自动化验收用例矩阵（TC-Q04-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q04-01** | 视觉能力前置拦截（0 上游调用） | 配置 `supportsVision=false` 的模型，提交含 PNG 的请求：前置门禁直接抛 `ModelCapabilityViolationException`（HTTP 400），Mock 上游调用次数 = 0 |
| **TC-Q04-02** | 用户传图 + 视觉模型完整往返 | 上传真实最小合法 PNG（校验 Magic Bytes），发给 `supportsVision=true` 的 Mock Provider：断言 `SpringAiMessageMapper` 发出的请求体含图片 `Media`、数据库 `sessions.messages_json` 不含 Base64 字节串（仅含 `mediaId`） |
| **TC-Q04-03** | MCP 截图附件回填闭环 | 模拟 MCP 工具返回 `ImageContent(image/png)`：工具执行落库生成 `media_attachments` 记录，下一轮 ReAct 请求自动携带该截图发给视觉模型，最终输出视觉判断结论 |
| **TC-Q04-04** | 安全边界与非法载荷拦截 | ① 伪造 `.png` 实为纯文本脚本 → 400；② 超过 `maxBytes` → 400；③ 单请求超图片数上限 → 400；④ 令牌 B 访问项目 A 上传的 `mediaId` → 403 |
| **TC-Q04-05** | 视觉 Token 预算超限与历史降级 | 构造多轮带图历史触发 019 预算收缩：较早轮次图片被降级为文本占位且不拆散 `HistoryUnit`，当前轮图片保留；必需段 + 当前图超窗口直接 `CONTEXT_BUDGET_EXCEEDED` |
| **TC-Q04-06** | CLI `--image` 与旧文本会话回归 | `qos-agent run --image <png> --output json` 正常执行返回 0；同步回归 019/020 既有纯文本测试全部通过 |

### H3 · 双轨迁移与前端验证

- [ ] SQLite 与 PostgreSQL 双轨 `V26__media_attachments.sql` 均通过测试验证（PG 使用 `TIMESTAMPTZ`）。
- [ ] 前端 `npm ci && npm run build` 通过；在 Vue 调试台验证上传图片、预览缩略图与查看会话历史图片无报错。

### H4 · 全局红线核对

- [ ] 媒体存储严格校验受管目录实路径与 `Sandbox.enforce`，严禁路径穿越读取宿主机任意图片。
- [ ] 媒体文件 I/O 全部在数据库事务外执行，不占用连接池、不钉住虚拟线程。

### H5 · 完成签收

- [ ] TC-Q04-01 ~ 06 全部自动化实跑全绿，输出 `acceptance-report.md` 并更新总索引。

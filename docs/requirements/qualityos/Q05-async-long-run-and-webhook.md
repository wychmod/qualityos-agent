# PRD-Q05：长耗时异步运行、Webhook 回调与证据持久化归档

> **本 PRD 是干什么的**：打破原 `SableOS` 为同步聊天设计的“60 秒超时 / 10 轮迭代”短交互天花板，让 `qualityos-agent` 真正扛得住企业级测开任务（例如 15 分钟的 E2E 探索、全量测试失败归因或自愈循环）。同时交付可靠的**异步提交 + HMAC 签名 Webhook 回调（带幂等、重试与死信）**供 `qualityos-hub` 和 CI 调度，并将 034 临时产物升级扩展为支持**测试证据永久归档（截图、Playwright Trace、JUnit/Allure XML，支持本地受管目录与 S3/MinIO 对象存储）**。

---

## 1. 背景与目标

- **现状缺口**：
  1. `AgentCallExecutor` 默认 60s 硬超时、`ReActLoop` 默认 `maxIterations = 10`，远远不够一次多步测试生成+编译+跑测+修复闭环；
  2. 现有 Web 接口偏同步或 SSE 长连接，但 CI/CD 和测开平台更需要**“提交即返回 202 `runId` → 后台跑完通过 Webhook 回调结果”**的异步解耦机制；
  3. 034 当前只管“到期自动清理的临时缓存/快照”，但测开必须将失败截图、Trace、测试报告作为**不可随意清理的永久测试证据**与构建号/用例号绑定保存。

## 2. 范围边界

### 2.1 本期必须做（In Scope）

1. **分级超时与长运行生命周期治理**：
   - 在 `Profile` 与 Run 请求中支持可配置执行预算：`timeoutSeconds`（默认仍 60s 兼容同步调用，异步运行可配最高 1800s / 30min，上限受服务端全局配置 `qualityos.run.max-async-timeout-seconds` 封顶）与 `maxIterations`（可配最高 50 轮，受全局上限封顶，并通过 `RunContext.maxIterationsOverride` 生效到 `ReActLoop`）。
   - **长任务心跳与看门狗**：长任务执行期间每 15 秒更新 `runs.heartbeat_at`（Flyway V27，PG 列为 `TIMESTAMPTZ`）；重启对账时发现处于 `ACCEPTED`/`RUNNING`（`heartbeat_at IS NULL` 或超心跳阈值）的孤儿运行自动收敛为 `FAILED(terminalReason=RESTART_INTERRUPTED)`（复用 018 既有 `RunStatus.FAILED` 契约），不再卡死会话锁。
   - **并发限流队列**：异步运行使用独立有界虚拟线程调度器 + 并发信号量（按全局与 `projectId` 限流），排队超限返回 429 + `Retry-After`（幂等查重优先于信号量获取），避免并发 CI 风暴把节点打垮。
2. **异步运行受理与可靠 Webhook 回调（Flyway V27）**：
   - 新增 `POST /api/v1/runs/async`（经 `AccessAuthorizer` 与 `ProjectScopeRequestSupport.reconcile` 鉴权隔离，初始状态返回 `RunStatus.ACCEPTED`）：必需 `Idempotency-Key`（同键同载荷幂等返回已有 `runId`，同键不同载荷返回 409），可选 `callbackUrl`、`callbackHeaders`（仅允许 `^X-Callback-[A-Za-z0-9-]+$` 白名单头，值 ≤ 256 字符、零 CR/LF）、`externalRef`（如 `mrId`/`buildId`/`jobId`）。
   - `callbackUrl` 受理期与投递前**双道校验**（`qualityos-core` 定义 `WebhookUrlValidator` SPI，`boot` 装配 `Sandbox.enforce(HTTP_REQUEST)`；投递线程显式打开目标 `ProjectContextHolder` 作用域）：不合规返回 403 + 禁止 HTTP 自动重定向（`Redirect.NEVER`，`3xx` 直接落 `FAILED_SANDBOX`），防 SSRF。
   - 新增表 `run_webhook_deliveries`：运行进入唯一终态（`COMPLETED`/`FAILED`/`CANCELLED`/`TIMED_OUT`）后落一条待投递记录，携带 HMAC-SHA256 签名头（`X-QualityOS-Signature` + `X-QualityOS-Timestamp` + `X-QualityOS-Delivery-Id`）异步投递；失败按指数退避重试（默认最多 5 次：5s / 15s / 60s / 300s / 900s），耗尽落 `DEAD_LETTER`，提供查询与手工重放接口 `POST /api/v1/webhooks/deliveries/{id}/replay`。
   - 同步接口仍维持短超时保护，清晰区隔“短交互”与“长任务”。
3. **测试证据持久化归档（扩展 034 产物体系）**：
   - 扩展 `ArtifactCategory` 新增 `TEST_EVIDENCE`，保留策略新增 `ArtifactRetentionMode.PERMANENT`（默认永不进入 034 自动清理候选，除非显式通过管理员归档策略调整）。
   - 抽象 `ArtifactBlobStore` SPI：提供 `LocalManagedBlobStore`（默认零外部依赖）与 `S3CompatibleBlobStore`（对接 MinIO / AWS S3 / 阿里云 OSS 兼容协议，支持预签名只读下载链接）。
   - 新增表 `test_evidences`：将产物与 `(project_id, env, run_id, build_id, case_id, evidence_type)` 关联（`evidence_type`: `SCREENSHOT | PLAYWRIGHT_TRACE | JUNIT_XML | ALLURE_ZIP | LOG_BUNDLE | DIFF_REPORT`），支持按 `buildId` / `runId` / `caseId` 查询证据清单。

### 2.2 本期明确不做（Out of Scope）

- 不引入外部消息队列（Kafka/RabbitMQ），首版基于关系库事务表 + 有界虚拟线程投递器实现 Transactional Outbox 语义（未来可平滑替换实现）。
- 不做 Allure 报表前端渲染器（报表展示归 `qualityos-hub`，引擎负责存与查）。

---

## 3. 功能需求（FR）

- **FR-Q05-01（长超时与迭代上限双层约束）**：调用方请求的超时/轮数超过服务端安全封顶值时返回 400；在合规范围内，Agent 可稳定运行超 60 秒、超过 10 轮而不被误杀。
- **FR-Q05-02（唯一终态与精确一次回调意图）**：无论运行是自然结束、失败、取消还是超时，只产生恰好 1 条 `run_webhook_deliveries` 记录；投递载荷包含 `runId`、`externalRef`、`status`、`terminalReason`、`structuredOutput`（如有）、`evidenceSummary` 与 `usage`。
- **FR-Q05-03（回调安全与可重放）**：Webhook 接收方可用共享密钥验证 HMAC 签名防篡改与防重放；接收方短暂宕机 503 时自动退避重试，恢复后成功送达；进入死信后可通过管理 API 手动重放。
- **FR-Q05-04（永久证据防误删）**：034 预览清理接口（`GET /api/v1/artifacts/cleanup/preview`）与执行清理永远不得把 `PERMANENT` 模式的 `TEST_EVIDENCE` 标为 `ELIGIBLE`，即使超出常规 TTL 也必须保护。

---

## 4. Harness 验证体系（必须全部通过才算完成）

### H1 · 静态、架构与并发红线

- [ ] `mvn -B clean verify` 全绿；所有异步执行器与 Webhook 投递器均采用显式有界虚拟线程工厂 + `RuntimeContextSnapshot` 传播，**零新增 `TaskDecorator`**，**零 `synchronized` 内阻塞网络/DB I/O**。

### H2 · 自动化验收用例矩阵（TC-Q05-01 ~ 06）

| 用例 ID | 验证点 | 必须覆盖的自动化断言 |
| --- | --- | --- |
| **TC-Q05-01** | 异步长运行 + 幂等受理 + 超过原 10 轮限制 | 调用 `POST /api/v1/runs/async`（`maxIterations=15`，带 `Idempotency-Key`）：① 同键同体并发 2 次返回同一 `runId`（`{202, 200}`）；② 同键改体返回 409；③ Mock 模型连续执行 12 轮只读工具后完成：终态 `COMPLETED`、全链路心跳被刷新、审计工具数 = 12 |
| **TC-Q05-02** | Webhook 签名验签与失败退避重放 | 本地起真实 Mock HTTP Server：前 2 次返回 503、第 3 次返回 200；断言回调自动重试至成功、请求头 HMAC-SHA256 验签通过且与载荷字节完全匹配、投递表终态 `DELIVERED`；另测持续 500 耗尽重试落 `DEAD_LETTER`，切 200 后调 `/replay` 变为 `DELIVERED` |
| **TC-Q05-03** | Webhook SSRF 与沙箱双道拦截 | `callbackUrl` 指向未在白名单的域名或返回 302 跳转到内网地址：受理期或投递期直接拦截（零跟随跳转、`FAILED_SANDBOX`），确保 `Redirect.NEVER` 生效 |
| **TC-Q05-04** | 重启心跳对账防孤儿卡死 | 在真实 SQLite 写入一条 `status=RUNNING` 且 `heartbeat_at` 超过阈值的运行记录，重启启动对账：自动收敛为 `FAILED(RESTART_INTERRUPTED)`、释放会话占用、补建一条终态 Webhook 投递记录 |
| **TC-Q05-05** | 永久测试证据归档与防 034 误删 | 登记 `TEST_EVIDENCE`（`PERMANENT`，绑定 `buildId=B-1001, caseId=C-42`），将发布时间设为 365 天前：调 034 清理预览返回为空/不可删、强制指定该 `artifactId` 提交清理被拒绝保留；按 `buildId=B-1001` 查询完整返回证据列表与校验和 |
| **TC-Q05-06** | S3 兼容存储 SPI 契约测试 | 针对 `S3CompatibleBlobStore` 使用 Mock S3 端点（或本地兼容桩）验证 `put / get / head / presign / delete` 与 SHA-256 一致性，无凭证时 fail-fast 报错 |

### H3 · 双轨迁移与回归验证

- [ ] SQLite 与 PostgreSQL 双轨 `V27__async_runs_webhooks_and_evidence.sql` 均通过回放与唯一索引测试（PG 时间列为 `TIMESTAMPTZ`）。
- [ ] 回归 018（SSE/单终态）与 034（临时产物清理全部 TC-034-01~04）零退化。

### H4 · 全局红线核对

- [ ] Webhook 密钥在配置日志、诊断报告（031）与 API 响应中 100% 脱敏，绝不明文落库或回显。
- [ ] Webhook HTTP 客户端必须显式设置 connect/read 超时，不允许无限挂起。

### H5 · 完成签收

- [ ] TC-Q05-01 ~ 06 全部自动化实跑全绿，输出 `acceptance-report.md` 并更新总索引。

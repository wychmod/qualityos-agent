# 验收报告：PRD-Q05 长耗时异步运行、签名 Webhook 回调与测试证据永久归档（`070-async-long-run-webhook`）

- **验收日期**：2026-12-29
- **对应 PRD**：`docs/requirements/qualityos/Q05-async-long-run-and-webhook.md`
- **验收状态**：✅ 本地全模块 `mvn -B clean verify` 通过（本地仅 `SafeFileChangesIntegrationTest#fileChangesPreviewAndRollbackOverHttp` 因 virtiofs 工作区不支持 `DefaultFilesystemProtectionProbe` 报环境性 error，排除该用例后全绿；推送后的 CI 以实际门禁为准），静态门禁（Spotless / Checkstyle / 阿里 P3C / SpotBugs+FindSecBugs / ArchUnit）通过
- **Flyway 迁移**：**V27**（`async_runs_webhooks_and_evidence`，SQLite / PostgreSQL 双轨；新表 `env` 列宽与 V25 / JPA 对齐为 `VARCHAR(64)`）
- **分支**：`wychmod/feat-070-async-webhook`（PR #58）
- **基线**：merge-base `deaaf6c`（已含 Q03 加固、Q04 评审修复与已交付的 068 / 069），基线 `Surefire 2,548 + Failsafe 15 = 2,563`；本 Feature 净增 **65** 项，落地后 **2,628**（本地排除 1 个环境性用例后 Surefire 2,613 + Failsafe 15）

> **门禁口径说明**：本轮已实际在仓库根运行 `mvn -B clean verify`；本地 virtiofs 下仅
> `SafeFileChangesIntegrationTest` 1 项环境性 error（基线同样复现，非产品缺陷），
> 用 `mvn -B verify -Dtest='!SafeFileChangesIntegrationTest'` 复核全模块测试、Failsafe 与静态插件全部通过。
> CI 在 ubuntu ext4 + PostgreSQL 16 service 上执行完整 `mvn -B clean verify`。

---

## 1. 门禁实跑结果

### 1.1 测试（`qualityos-*/target/{surefire,failsafe}-reports/TEST-*.xml` 口径）

命令（仓库根，11 个业务模块全部执行）：

```text
mvn -B test            # Surefire
mvn -B verify -Dsurefire.skip=true   # Failsafe（IT）
```

| 模块 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: |
| qualityos-core | 1025 | 0 | 0 | 0 |
| qualityos-tool | 421 | 0 | 0 | 0 |
| qualityos-web | 330 | 0 | 0 | 0 |
| qualityos-storage | 237 | 0 | 0 | 0 |
| qualityos-boot | 156 | 0 | 0 | 2 |
| qualityos-cli | 116 | 0 | 0 | 0 |
| qualityos-persona | 98 | 0 | 0 | 0 |
| qualityos-memory | 73 | 0 | 0 | 0 |
| qualityos-provider | 72 | 0 | 0 | 0 |
| qualityos-channel-cli | 57 | 0 | 0 | 0 |
| qualityos-knowledge | 28 | 0 | 0 | 0 |
| **Surefire 合计** | **2,613** | **0** | **0** | **2** |
| **Failsafe 合计** | **15** | **0** | **0** | **1** |
| **总计** | **2,628** | **0** | **0** | **3** |

- 上表为排除环境性用例 `SafeFileChangesIntegrationTest`（4 项）后的全量结果；未排除时 Surefire 为 2,617 项、1 error（即该环境性用例），其余为 0 failure / 0 error。
- 3 项 skipped 全部是「本地无 PostgreSQL 实库」的 `assumeTrue`（与既有 3 条 PG IT 同口径）；CI 的 PostgreSQL 16 service 会实跑这些用例。
- 基线演进：`deaaf6c` 实测 2,563 → 本 Feature **净增 65** 项，落地后 2,628。本轮修复与合并补充的回归用例：storage +5（S3 签名复算/编码 3 + 迁移与补偿过滤 2）、boot +4（执行器拒绝回滚 1 + 启动补偿分页 2 + 心跳确定性 1）、web +19（异步入口 6 + 证据 6 + 投递 5 + 媒体装配 2）。

### 1.2 静态与安全门禁

| 关卡 | 命令 | 结果 |
| --- | --- | --- |
| 格式 | `mvn -B spotless:apply`（已执行）→ `mvn -B validate` | ✅ BUILD SUCCESS |
| Checkstyle（google_checks，含测试代码） | `mvn -B validate` | ✅ BUILD SUCCESS |
| 阿里 P3C（PMD 6.55，8 个 `ali-*` ruleset） | `mvn -B compile pmd:check` | ✅ BUILD SUCCESS（4 处复杂度/魔法值违规已按规则修正，未加任何抑制） |
| SpotBugs（effort Max / threshold Low）+ Find Security Bugs | `mvn -B compile spotbugs:check` | ✅ 0 BugInstance（见下方「抑制清单」） |
| ArchUnit（`core` 不依赖 `tool` 等） | `ArchitectureTest`（随 boot 测试） | ✅ 4/4 通过 |

**SpotBugs 定点抑制清单（全部为确证误报，均带 `justification` 与撤销条件）**：

| 位置 | 规则 | 理由 |
| --- | --- | --- |
| `WebhookProperties` | `EI_EXPOSE_REP` | `backoffDelays` 已在紧凑构造器 `List.copyOf`，返回的是不可变表 |
| `WebhookPropertiesBinding` | `EI_EXPOSE_REP` | 同上 |
| `WebhookDispatcher` | `EI_EXPOSE_REP2` | 七个参数都是装配根注入的协作者，共享同一引用即设计意图 |
| `JpaWebhookDeliveryStore` | `EI_EXPOSE_REP2` | `repository` 是 Spring 注入的协作者 |
| `TestEvidenceApiController` / `WebhookDeliveryApiController` | `CT_CONSTRUCTOR_THROW` | 构造器只做赋值与纯函数式归一，自身不抛异常 |
| `WebhookDeliveryApiController`（注入 `Clock` 的完整构造器） | `EI_EXPOSE_REP2` | 参数均为装配根注入的共享协作者（存储 / 投递器 / 校验器 / 授权器 / 时钟） |

`CRLF_INJECTION_LOGS` 全部按项目既有形态（LOG 实参里直接写字面量 `replaceAll("[\r\n]", "_")`）修正，**未加抑制**。

---

## 2. Harness 用例落点（TC-Q05-01 ~ TC-Q05-06）

| 用例 | 验证目标 | 自动化测试落点（真实类名#方法名） | 结果 |
| --- | --- | --- | --- |
| **TC-Q05-01** | 异步长运行 + 幂等受理 + 突破 10 轮上限 | `com.qualityos.boot.run.AsyncLongRunAndWatchdogTest#concurrentIdempotentSubmissionsShareOneRun`、`#overCapRequestsAreRejectedBeforeAnyRunRow`、`#twelveIterationRunCompletesWithHeartbeat`、`#heartbeatIsRefreshedAcrossOneInterval`、`#executorRejectionRollsBackRunRowWithoutCallback` | ✅ PASS |
| **TC-Q05-02** | Webhook 签名验签 + 失败退避 + 死信重放 | `com.qualityos.boot.webhook.WebhookDeliveryTest#retriesUntilSuccessWithVerifiableSignature`、`#exhaustedRetriesBecomeDeadLetterAndReplayRecovers`、`#claimIsExclusive` | ✅ PASS |
| **TC-Q05-03** | Webhook SSRF 与沙箱双道拦截（`Redirect.NEVER`） | `WebhookDeliveryTest#nonAllowlistedUrlIsRejectedAtIngress`、`#redirectIsBlockedAndMarkedFailedSandbox`、`#preDeliveryRevalidationBlocksTightenedAllowlist`、`#dispatcherOpensProjectScopeInsideTask` | ✅ PASS |
| **TC-Q05-04** | 重启心跳对账防孤儿卡死 + 回调补建 | `AsyncLongRunAndWatchdogTest#startupReconciliationUsesHeartbeatAndEnqueuesCallback`；持久化侧另由 `com.qualityos.storage.MigrationV27AsyncWebhookEvidenceTest#reconcileOrphanedRunsUsesHeartbeatCutoff`、`#terminalRunsPendingCallbackFiltersByCallbackUrl`、`#terminalRunsPendingCallbackSkipsExistingDeliveriesAndPagesPastHundred` 与 `WebhookStartupCatchUpTest#catchUpPagesBeyondSingleBatch` 钉住 | ✅ PASS |
| **TC-Q05-05** | 永久测试证据归档 + 防 034 误删 + 按 `buildId` 查询 | `com.qualityos.boot.artifact.PermanentTestEvidenceTest#permanentEvidenceIsNeverEligibleForCleanup`、`#forcedCleanupOfPermanentEvidenceIsRejectedBeforeBatchCreation`、`#queryByBuildIdReturnsFullMetadata`、`#evidenceWithoutRunUsesSentinelSourceRunId`、`#localBlobStoreRoundTrip` | ✅ PASS |
| **TC-Q05-06** | S3 兼容存储 SPI 契约（`put/get/head/presign/delete` + fail-fast + 真实 SigV4 签名复算） | `com.qualityos.storage.artifact.S3CompatibleBlobStoreTest`（10 项：往返字节与 SHA-256、SigV4 头齐全、PUT/presign 独立签名复算、跨零点时钟 dateStamp 复用、presign 参数与 ttl、无凭证 fail-fast、越界键拒绝、`toString` 脱敏、路径与查询编码） | ✅ PASS |

### 逐条断言要点

- **TC-Q05-01**：① 同键同体并发两次 → `{replayed=false, replayed=true}` 且 `runId` 相同，`findByIdempotencyKey` 只有一条；② 同键改摘要 → `ArtifactConflictException`（Web 层 409）；③ `timeoutSeconds=1801` / `maxIterations=51` / `timeoutSeconds=0` → `IllegalArgumentException`，`runs` 行数**不变**；④ `maxIterations=15` 的运行由脚本化模型连跑 **12 轮** `echo_probe` 后 `COMPLETED`，`tool_invocations` 恰好 12 条且全部 `execution_mode=REAL`、`success=true`，`heartbeat_at` 非空（心跳间隔压到 200ms 便于观测机制生效）。
  - **为什么必须是 12 轮**：旧上限 10 轮会在第 11 轮前以 `MAX_ITERATIONS` 收尾；本用例直接证明了「超过 10 轮」这条 FR 真正生效。
- **TC-Q05-02**：本地 `HttpServer` 前两次 503、第三次 200 → `DELIVERED`、`attemptCount=3`、接收端恰好收到 3 次；**三次的正文逐字节相同**，且每一跳的 `X-QualityOS-Signature` 都能用共享密钥按 `HMAC-SHA256(timestamp + "." + payload)` 独立验过；持续 500 至 `maxAttempts=3` → `DEAD_LETTER`（`lastHttpStatus=500`、`lastError` 含 `HTTP_500`），接收端恢复后 `replay` → `PENDING`（`attemptCount` 归零）→ 立即投递 → `DELIVERED`。
- **TC-Q05-03**：① 白名单外的地址在受理期直接抛 `WebhookSandboxDeniedException` → 零请求；② 对端 302 → `FAILED_SANDBOX`、`lastError` 含 `REDIRECT_BLOCKED_302`、接收端**只收到 1 次**（未跟随跳转）；③ 白名单在受理后被收紧 → 投递前二次校验拦下，落 `FAILED_SANDBOX` 且零请求；④ 投递线程内 `ProjectContextHolder.current()` 恰为投递记录的 `(projectId, env)`，任务结束后不残留。
- **TC-Q05-04**：真实 SQLite 三条 `RUNNING` 行——心跳 600 秒前（孤儿）、心跳 2 秒前（新鲜）、心跳 600 秒前且带 `callbackUrl`。启动对账只把两条过期行收敛为 `FAILED(RESTART_INTERRUPTED)`，心跳新鲜的保持 `RUNNING`；**只有带回调那条**触发了 outbox 写入。
- **TC-Q05-05**：`retention_mode=PERMANENT` 的 `TEST_EVIDENCE` 发布时刻拨到 365 天前，034 `preview` 里资格恒为 `RETAINED`、原因码 `PERMANENT_RETENTION`、`estimatedReclaimableBytes=0`（按类别过滤与全量列举两种口径都验）；强制把它放进清理选择 → `ArtifactConflictException`（409 语义），**批次行都未创建**，物理文件与字节数原样；`findByBuildId` 返回 2 条且带 64 位 SHA-256。
- **TC-Q05-06**：真 HTTP 桩当 S3 端点——`put` 返回的 `sha256` 与写前一致（且请求头 `x-amz-content-sha256` 就是正文摘要）、`get` 字节逐字节相同、`head` 元数据正确、`delete` 首次 `true` 再次 `false`；`Authorization` 含 `Credential=<AK>/20261229/us-east-1/s3/aws4_request`、`SignedHeaders`、`Signature`；**测试侧独立实现 HMAC 链复算 PUT 的 `Authorization` 与 presign 的 `X-Amz-Signature`**，断言 `X-Amz-Credential` 中 `/` 编码为 `%2F`、时钟跨零点时仍复用 scope 的 dateStamp；`presign` 产出带 `X-Amz-*` 的带签名 URL 且 ttl 不同则 URL 不同、**零请求**；凭证缺失时 `put` / `presign` 立即 `IllegalStateException` 且零请求。

---

## 3. V27 双轨迁移

| 轨道 | 文件 | 验证 |
| --- | --- | --- |
| SQLite | `db/migration/sqlite/V27__async_runs_webhooks_and_evidence.sql` | `MigrationV27AsyncWebhookEvidenceTest#sqliteSchemaHasAsyncColumnsAndNewTables`：真 SQLite 跑完 V1→V27 后 `runs` 七个异步列、`temporary_artifacts.retention_mode`、两张新表 15 / 14 列齐备，六个索引齐备；`heartbeat_at` / `created_at` 的列类型为 **INTEGER**（epoch 毫秒），不是 TEXT |
| PostgreSQL | `db/migration/postgresql/V27__async_runs_webhooks_and_evidence.sql` | `#postgresqlV27UsesTimestamptzForInstantColumns`：脚本包含四处 `TIMESTAMPTZ`（`heartbeat_at` / `next_retry_at` / `created_at` / `updated_at`）、**不含**任何 `*_at BIGINT`、`BIGINT` 只出现在 `size_bytes`；部分唯一索引 `WHERE idempotency_key IS NOT NULL` 齐备；`#postgresqlV27EnvColumnsMatchJpaLength`：两张新表的 `env` 列均为 `VARCHAR(64)`，与 V25 / JPA 实体一致 |
| 唯一索引 | 同侧 | `#idempotencyIndexEnforcesUniquenessOnlyForNonNullKeys`：同 `(project, env, key)` 第二条被约束挡下（`DataAccessException`），`idempotency_key IS NULL` 的同步历史行不参与唯一约束（可插入多条），不同项目同键允许 |

**为什么 SQLite 用 INTEGER**：本档历史口径就是 epoch 毫秒 + `hibernate.type.preferred_instant_jdbc_type: TIMESTAMP`；
改成 TEXT 存 ISO 串会让读写两侧格式必然不一致（V1–V26 的踩坑记录）。

---

## 4. 关键实现与架构取舍

| 主题 | 决策 |
| --- | --- |
| **`core -> tool` 红线** | `WebhookDispatcher`（core）只依赖 core 内的窄口 `WebhookUrlValidator`；真正的 `Sandbox.enforce(HTTP_REQUEST)` 在 `boot/webhook/WebhookConfiguration#webhookUrlValidator` 装配，并把 `SandboxViolationException` 翻译成 core 的 `WebhookSandboxDeniedException`（Web 403 / 投递 `FAILED_SANDBOX`）。`ArchitectureTest` 4/4 通过。 |
| **不新增状态** | 复用 `RunStatus.ACCEPTED`（受理）与 `RunStatus.FAILED` + `terminalReason="RESTART_INTERRUPTED"`（孤儿收敛），未引入 `QUEUED` / `ABORTED`。 |
| **幂等先于并发闸门** | `AsyncRunService#submit` 的固定顺序：预算封顶（400）→ 幂等判定（200/409）→ 全局 / 项目 `Semaphore`（429 + `Retry-After`）→ 受理 → 提交执行器。**并发同键的竞态**在唯一索引上兜底：输掉的那条回到幂等语义（同摘要 200 / 不同摘要 409），不会暴露成 500。 |
| **心跳与判死同一条巡检线程** | 复用 `RunCoordinator` 既有的 50ms watchdog 循环，每 `heartbeatInterval` 刷新活跃运行的 `heartbeat_at`；不新增线程，也保证「续期」与「判死」看到同一份活跃表快照。等待中的运行不续期（它已交出线程）。 |
| **严格 CAS 的 Outbox** | 认领：`select` 候选 + 逐条 `update ... where status in (PENDING,RETRYING) or (DISPATCHING and lease expired)`；结算：`where status='DISPATCHING' and attempt_count=:expected`。租约过期的 `DISPATCHING` 可被重新认领——否则崩在「已认领未结算」之间的行会永久卡住。 |
| **`Redirect.NEVER` + 双道沙箱** | JDK `HttpClient` 显式 `Redirect.NEVER` + connect 5s / 单请求 15s；受理期与投递前各校验一次；任何 3xx → `FAILED_SANDBOX`（`REDIRECT_BLOCKED_<code>`），**不消耗重试预算**（重试不会让白名单变宽）。 |
| **HMAC 口径** | `HMAC_SHA256(secret, "<epochSeconds>.<rawPayload>")` → `X-QualityOS-Signature: v1=<hex>`；时间戳纳入签名，接收方才能同时防篡改与防重放；`v1=` 前缀是版本位。密钥留空时**拒绝投递**（不发无签名请求）。 |
| **回调头持久化** | 受理期通过白名单校验的头写进 `runs.callback_headers_json`（JSON 对象）；投递时按原样发出。放在运行行而不是只放投递行：重启后的补偿扫描要从运行行重建投递记录，头必须跟着走。 |
| **载荷受理即固化** | `payload_json` 写入后不再变化：重试与人工重放发的都是同一串字节（否则验签必失败，或两次投递给出不同结论）。 |
| **永久证据** | `ArtifactCategory.TEST_EVIDENCE` + `ArtifactRetentionMode.PERMANENT` + `temporary_artifacts.retention_mode`。三重保护：策略层 `ArtifactRetentionPolicy.evaluate` 在**所有时间/引用判定之前**返回 `RETAINED(PERMANENT_RETENTION)`；受理层 `DefaultArtifactCleanupServiceImpl.submit` 在 `store.createRun` **之前**整体 409；类别层 `ArtifactCategory.temporaryCategories()` 让 034 的遍历口径只有一处答案。上传上限 25 MiB 与 Spring multipart 单文件上限一致；`buildId` / `caseId` / MIME 在写 blob 前校验（≤128 字符、合法 MediaType），失败时回滚已提交产物行与 blob。 |
| **零新依赖的 S3** | 纯 JDK 21 手写 SigV4（`MessageDigest` / `Mac` / `HttpClient`），五个动词 + 预签名 GET。没有 AWS SDK v2 的 Netty/序列化栈，fat JAR 体积与 CVE 面都不变。 |
| **无 `synchronized` / 无第二 `TaskDecorator`** | 并发控制全部用 `Semaphore` / `ReentrantLock` / `Atomic*`；异步运行与投递线程都用 `RuntimeContextSnapshot.capture()` + `wrapRunnable` 显式传播；容器内仍只有 `ObservabilityConfig` 那一个 `TaskDecorator`。 |
| **启动补偿** | `RunStartupReconciler`：心跳过期或为空的 `RUNNING` + 全部 `ACCEPTED` 收敛为 `FAILED(RESTART_INTERRUPTED)`，并为带 `callbackUrl` 的行补建 outbox；`WebhookConfiguration#webhookStartupCatchUp` 另扫「终态带回调但无投递记录」补建（覆盖「终态已落库、回调未写入即崩」），查询侧以 `NOT EXISTS` 过滤已有投递记录并分页扫描直到没有新候选，避免最老 100 条已投递历史挡住新缺失记录。补偿只补记录，不直接发——投递仍走同一套 CAS / 沙箱 / 退避。 |
| **构造器兼容** | `RunRecord`（18/20/22 参重载 + 主构造新增 7 列，`timeoutSeconds`/`maxIterations` 用 `Integer` 以免「拆箱再装箱」）、`TemporaryArtifact`（18 参重载）、`PublishArtifact`（6 参重载）、`RunStore`（新增方法全部 `default`）、`RunProperties`（2 参重载 + `@ConstructorBinding`）、`RunStartupReconciler`（2 参重载）、`RunApiController`（新增最后两个参数的完整装配重载）。既有 57 处 `new RunRecord(...)` 调用点零改动。 |

---

## 5. 与 034 清理逻辑的兼容说明

1. **预览**：`ArtifactRetentionPolicy.evaluate` 的永久分支放在**最前**（先于 `DELETED` / `CLEANING` / `ACTIVE_SOURCE_RUN` / `PROTECTED_REFERENCE` / 到期判定）。原因：那几条分支都可能返回 `ELIGIBLE`，把永久判定放后面会被它们抢先命中。到期时刻仍照算并回传，管理端能看见「它有多老、按哪条 TTL 算」。
2. **执行**：`DefaultArtifactCleanupServiceImpl.submit` 在 `requireAdmin` 与幂等判定之后、`store.createRun` **之前**逐条 `store.find` 检查；命中永久即 409（`ArtifactConflictException`，`PERMANENT_RETENTION`），**不创建批次行**。选择「整体拒绝」而非「静默剔除」：剔除会让调用方以为选中的都删了，账目对不上。
3. **类别遍历**：`ArtifactRetentionIT` 的四处 `ArtifactCategory.values()` 改为 `ArtifactCategory.temporaryCategories()`（spec `plan.md` §4 明列的改造点），`ManagedArtifactStorage` 的根解析仍遍历全部类别（永久类也需要受管根）。
4. **回归**：`ArtifactRetentionIT`（5 项，TC-034-01~04）与 `ArtifactMigrationAndStoreTest`（210→仍是原集合）全绿；TC-Q05-05 另证「365 天前的永久证据仍不可回收」。

---

## 6. 改动文件清单

### 新增（`qualityos-core`）

- `run/`：`RunBudgetPolicy`、`AsyncRunRequest`、`AsyncRunSubmitResult`、`AsyncRunThrottledException`、`AsyncRunService`
- `webhook/`：`WebhookDelivery`、`WebhookDeliveryStatus`、`WebhookDeliveryStore`、`WebhookUrlValidator`、`WebhookSandboxDeniedException`、`WebhookSigner`、`WebhookDispatcher`、`WebhookPayloadBuilder`、`WebhookOutbox`、`WebhookProperties`
- `artifact/`：`ArtifactRetentionMode`、`EvidenceType`、`TestEvidence`、`TestEvidenceStore`、`ArtifactBlobStore`、`EvidenceSummaryReader`

### 新增（`qualityos-storage`）

- `db/migration/sqlite/V27__async_runs_webhooks_and_evidence.sql`、`db/migration/postgresql/V27__async_runs_webhooks_and_evidence.sql`
- `ConstraintViolations`（唯一约束冲突的统一判定：SQLite 档包成 `JpaSystemException` 而非子类）
- `webhook/`：`WebhookDeliveryEntity`、`WebhookDeliveryRepository`、`JpaWebhookDeliveryStore`
- `artifact/`：`TestEvidenceEntity`、`TestEvidenceRepository`、`JpaTestEvidenceStore`、`LocalManagedBlobStore`、`S3CompatibleBlobStore`
- 测试：`MigrationV27AsyncWebhookEvidenceTest`（12 项）、`artifact/S3CompatibleBlobStoreTest`（10 项）

### 新增（`qualityos-boot`）

- `run/AsyncRunConfiguration`（独立虚拟线程执行器 + `AsyncRunService`）
- `webhook/`：`WebhookConfiguration`（沙箱窄口实现、签名器、存储、载荷、Outbox、补偿、轮询启停）、`WebhookPropertiesBinding`
- `evidence/`：`EvidenceConfiguration`（后端选择 + 唯一 `ArtifactBlobStore`）、`EvidenceProperties`
- 测试：`run/AsyncLongRunAndWatchdogTest`（7 项）、`run/AsyncRunApiContractTest`（5 项）、`webhook/WebhookDeliveryTest`（9 项）、`webhook/WebhookStartupCatchUpTest`（2 项）、`artifact/PermanentTestEvidenceTest`（5 项）、`q05support/`（`Q05AsyncTestApplication`、`ScriptedLoopChatModel`、`EchoProbeTool`、`NoopHookEngine`）、`q05evidencesupport/Q05EvidenceTestApplication`

### 新增（`qualityos-web`）

- `api/RunApiController#submitAsync`（`POST /api/v1/runs/async`）+ 回调头白名单校验 + 请求规范化摘要
- `api/WebhookDeliveryApiController`（`GET /api/v1/webhooks/deliveries`、`POST .../{id}/replay`）
- `api/TestEvidenceApiController`（`POST/GET /api/v1/evidences`、`GET .../{id}/content`）
- `api/dto/`：`AsyncRunRequestView`、`AsyncRunAcceptedView`、`WebhookDeliveryView`、`TestEvidenceView`、`PresignTtl`
- 测试：`api/AsyncRunApiControllerTest`（6 项）、`api/TestEvidenceApiControllerTest`（6 项）、`api/WebhookDeliveryApiControllerTest`（5 项）、`api/RunApiControllerMediaWiringTest`（2 项，P0 媒体解析器 enforced 装配回归）

### 修改

| 模块 | 文件 |
| --- | --- |
| `qualityos-core` | `run/RunRecord`（+7 列，保留 18/20/22 参重载）、`run/RunContext`（`maxIterationsOverride` + `currentMaxIterations`）、`run/RunStore`（+4 个 `default` 方法及执行器拒绝回滚 `delete`）、`run/RunCoordinator`（`AsyncSpec`/`acceptAsync`/`prepare(4 参)`/心跳/`installWebhookOutbox`/终态入队/`discardAccepted`）、`run/AsyncRunRequest`（幂等键 ASCII 校验、回调头排序）、`run/AsyncRunService`（执行器拒绝回滚不落 FAILED/不回调）、`react/ReActLoop`（两处读生效轮数）、`artifact/ArtifactCategory`（`TEST_EVIDENCE` + `isPermanentOnly` + `temporaryCategories`）、`artifact/ArtifactRetentionPolicy`（永久分支前置）、`artifact/DefaultArtifactCleanupServiceImpl`（`submit` 前置 409）、`artifact/ArtifactStore`（`remove` 回滚默认方法）、`artifact/TemporaryArtifact`（`retentionMode`）、`artifact/PublishArtifact`（`retentionMode`）、`artifact/DefaultTemporaryArtifactRegistry`（透传保留模式）、`artifact/ArtifactIds`（`newEvidenceId`）、`artifact/ArtifactReasonCodes`（`PERMANENT_RETENTION`）、`webhook/WebhookDispatcher`（未配置密钥直接死信、响应体 discard） |
| `qualityos-storage` | `RunEntity`（+7 列）、`RunRepository`（+4 个查询/更新，补偿查询 `NOT EXISTS` 过滤已有投递并排序）、`JpaRunStore`（写入/映射/心跳/幂等/补偿/心跳对账/删除回滚）、`artifact/TemporaryArtifactEntity`（`retention_mode`）、`artifact/JpaArtifactStore`（insert 写保留模式、映射回读、`remove` 回滚）、`artifact/S3CompatibleBlobStore`（query 组件编码 `%2F`、签名复用 scope dateStamp）、`db/migration/postgresql/V27`（新表 `env VARCHAR(64)`） |
| `qualityos-web` | `GlobalExceptionHandler`（`AsyncRunThrottledException`→429 + `Retry-After`、`WebhookSandboxDeniedException`→403）、`api/RunApiController`（异步端点 + 完整装配重载、保留 1453f03 的 `MediaReferenceResolver` enforced 装配与幂等摘要覆盖 `callbackHeaders`/`outputSchema`、幂等键前置校验）、`api/TestEvidenceApiController`（回滚产物行与 blob、buildId/caseId/MIME 校验、上传上限 25 MiB）、`api/WebhookDeliveryApiController`（注入 `Clock` 用于重放时间戳）、`api/dto/AsyncRunRequestView`（JSON null 回调头 400） |
| `qualityos-boot` | `run/RunConfiguration`（预算策略、心跳、outbox、`@ConstructorBinding`、三处凭证进 `SensitiveDataSanitizer`）、`run/RunProperties`（+6 项，含 `@DefaultValue` 与 `@ConstructorBinding`）、`run/RunStartupReconciler`（心跳阈值 + 回调补建）、`webhook/WebhookConfiguration`（启动补偿分页扫描并过滤已投递）、`resources/application.yaml`（`qualityos.run.*` 新增 6 项、`qualityos.webhooks.*`、`qualityos.evidence.*`、`artifacts` 与 multipart 注释） |
| 测试夹具 | `boot/artifact/ArtifactRetentionIT`（两处 `values()` → `temporaryCategories()`） |
| 迁移列 | `runs.callback_headers_json`（V27 内，双轨） |
| 文档 | `specs/070-.../tasks.md`（23 项全部勾选）、`specs/070-.../data-model.md`（`env VARCHAR(64)`）、本报告、`docs/requirements/qualityos/README.md`、`specs/ROADMAP-Q02-Q09.md`；`AGENTS.md` / `ARCHITECTURE-BLUEPRINT.md` / `069/acceptance-report.md` 已从 `deaaf6c` 恢复 Q04 评审修复内容 |

**未改动**：`AGENTS.md`（与 base `deaaf6c` 保持一致；评审修复中误回退的 Q04 内容已从 `deaaf6c` 恢复，未保留回退）、`.specify/memory/constitution.md`、历史迁移 V1–V26、前端（本 Feature 无 UI 变更）。

---

## 7. 遗留项与说明

1. **PostgreSQL 本地未做实库回放**：本地无 PG 实库，V27 做脚本同构断言（`TIMESTAMPTZ` / 无 BIGINT 时间列 / 部分唯一索引 / `env VARCHAR(64)` 列宽），PG IT 在本地走 `assumeTrue`；CI 的 PostgreSQL 16 service 会实跑完整 `V1→V27`。
2. **SigV4 已补独立签名复算，仍未做「真实 MinIO 回放」**：本地用 `HttpServer` 桩断言了头齐全、路径与查询编码、载荷哈希与 presign 参数，并由 `S3CompatibleBlobStoreTest` 测试侧独立实现 HMAC 链复算 PUT 的 `Authorization` 与 presign 的 `X-Amz-Signature`（含 `%2F` 与跨零点 dateStamp）；真实 S3/MinIO 端到端回放仍建议在具备 MinIO 服务的环境补一条集成用例。
3. **`RunSummary` 不含 prompt/completion token**：回调载荷的 `usage.promptTokens` / `completionTokens` 目前恒为 `null`（035 的 `RunSummary` 只有计数、不拆 token）。这符合 020 的三态口径（`null` = 未统计），但若 Hub 侧需要真实 token 数，应改为从 `llm_calls` 聚合新增字段——属后续增强。
4. **回调头已端到端打通（本项在验收过程中发现并已修复）**：初版只做了「受理期白名单校验」而没有把校验过的头带到投递端。现已补 `runs.callback_headers_json`（V27 内新增一列）、`RunRecord.callbackHeaders`、`AsyncSpec.callbackHeaders` 与 outbox 透传，并由两条用例钉住：`AsyncLongRunAndWatchdogTest#callbackHeadersSurviveToDelivery`（持久化往返）与 `WebhookDeliveryTest#callbackHeadersAreActuallySent`（接收端真的收到 `X-Callback-Source: ci` / `X-Callback-Build: B-1001`）。
5. **`qualityos.run.cost` 与新字段同前缀**：`RunProperties` 是 `@ConfigurationProperties(prefix="qualityos.run")` 的 record，`cost` 由 `@Value` 单独读（既有实现），本次未动。新增的 6 个标量字段都有 `@DefaultValue`，零配置部署不会绑成 `0`。
6. **多实例并发闸门是本地的**：`Semaphore` 只在单进程内生效；多实例部署下「全局 16」实际是「每实例 16」。多实例限流属扩展阶段（与 25 节的调度锁同一取舍）。
7. **前端未接入**：异步运行、投递管理与证据查询三个端点目前只有 REST，管理台页面不在本 PRD 范围（PRD §2.2 明确报表渲染归 `qualityos-hub`）。

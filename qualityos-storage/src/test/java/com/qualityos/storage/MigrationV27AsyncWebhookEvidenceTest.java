package com.qualityos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.artifact.ArtifactCategory;
import com.qualityos.core.artifact.ArtifactRetentionMode;
import com.qualityos.core.artifact.EvidenceType;
import com.qualityos.core.artifact.TestEvidence;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.storage.artifact.JpaTestEvidenceStore;
import com.qualityos.storage.artifact.TestEvidenceRepository;
import com.qualityos.storage.webhook.JpaWebhookDeliveryStore;
import com.qualityos.storage.webhook.WebhookDeliveryRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * PRD-Q05 / FR-003：Flyway V27 双轨迁移与唯一索引的持久化层证据。
 *
 * <p>断言的是「真 SQLite 跑完 V1→V27 之后库长什么样」，而不是脚本文本：脚本同构可以在 PostgreSQL 档单独判（见 {@code
 * #postgresqlV27UsesTimestamptzForInstantColumns}）。
 */
class MigrationV27AsyncWebhookEvidenceTest {

  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @TempDir static Path tempDir;

  private static final AtomicInteger DB_SEQ = new AtomicInteger();

  private ConfigurableApplicationContext context;

  @AfterEach
  void closeContext() {
    if (context != null) {
      context.close();
      context = null;
    }
  }

  private ConfigurableApplicationContext start() {
    context =
        new SpringApplicationBuilder(StorageTestApplication.class)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.datasource.url=jdbc:sqlite:"
                    + tempDir.resolve("qualityos-v27-" + DB_SEQ.incrementAndGet() + ".db"),
                "spring.datasource.hikari.data-source-properties.journal_mode=WAL",
                "spring.datasource.hikari.data-source-properties.busy_timeout=5000",
                "spring.jpa.database-platform=org.hibernate.community.dialect.SQLiteDialect",
                "spring.flyway.locations=classpath:db/migration/{vendor}",
                "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP")
            .run();
    return context;
  }

  @Test
  @DisplayName("V27 SQLite：runs 异步列 / retention_mode / 两张新表与索引齐备")
  void sqliteSchemaHasAsyncColumnsAndNewTables() {
    start();
    JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);

    List<String> runColumns =
        jdbc.queryForList("select name from pragma_table_info('runs')", String.class);
    assertThat(runColumns)
        .contains(
            "idempotency_key",
            "request_hash",
            "callback_url",
            "external_ref",
            "heartbeat_at",
            "timeout_seconds",
            "max_iterations");

    List<String> artifactColumns =
        jdbc.queryForList(
            "select name from pragma_table_info('temporary_artifacts')", String.class);
    assertThat(artifactColumns).contains("retention_mode");

    List<String> deliveryColumns =
        jdbc.queryForList(
            "select name from pragma_table_info('run_webhook_deliveries')", String.class);
    assertThat(deliveryColumns)
        .containsExactlyInAnyOrder(
            "delivery_id",
            "run_id",
            "project_id",
            "env",
            "callback_url",
            "headers_json",
            "payload_json",
            "status",
            "attempt_count",
            "max_attempts",
            "next_retry_at",
            "last_http_status",
            "last_error",
            "created_at",
            "updated_at");

    List<String> evidenceColumns =
        jdbc.queryForList("select name from pragma_table_info('test_evidences')", String.class);
    assertThat(evidenceColumns)
        .containsExactlyInAnyOrder(
            "evidence_id",
            "artifact_id",
            "project_id",
            "env",
            "run_id",
            "build_id",
            "case_id",
            "evidence_type",
            "mime_type",
            "size_bytes",
            "sha256",
            "storage_backend",
            "blob_key",
            "created_at");

    List<String> indexes =
        jdbc.queryForList(
            "select name from sqlite_master where type = 'index' and name like 'idx_%'",
            String.class);
    assertThat(indexes)
        .contains(
            "idx_webhook_deliveries_poll",
            "idx_webhook_deliveries_scope",
            "idx_test_evidences_build",
            "idx_test_evidences_project_env_run",
            "idx_test_evidences_case",
            "idx_temporary_artifacts_retention_mode");

    // 时间列在本档必须是 INTEGER（epoch 毫秒），绝不能是 TEXT（ISO 串）。
    String createdAtType =
        jdbc.queryForObject(
            "select type from pragma_table_info('run_webhook_deliveries') where name = 'created_at'",
            String.class);
    assertThat(createdAtType).isEqualToIgnoringCase("INTEGER");
    String heartbeatType =
        jdbc.queryForObject(
            "select type from pragma_table_info('runs') where name = 'heartbeat_at'", String.class);
    assertThat(heartbeatType).isEqualToIgnoringCase("INTEGER");
  }

  @Test
  @DisplayName("幂等键唯一索引：同 (project, env, key) 第二条必须被挡；NULL 键不参与唯一约束")
  void idempotencyIndexEnforcesUniquenessOnlyForNonNullKeys() {
    start();
    RunRepository repository = context.getBean(RunRepository.class);

    repository.saveAndFlush(entity("run-a", "proj", "fat", "K1"));
    repository.saveAndFlush(entity("run-b", "proj", "fat", null));
    repository.saveAndFlush(entity("run-c", "proj", "fat", null));

    assertThatThrownBy(() -> repository.saveAndFlush(entity("run-d", "proj", "fat", "K1")))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);

    // 不同项目同键是允许的：幂等键的作用域是 (projectId, env)。
    repository.saveAndFlush(entity("run-e", "other", "fat", "K1"));
    assertThat(repository.findByProjectIdAndEnvAndIdempotencyKey("proj", "fat", "K1"))
        .isPresent()
        .get()
        .extracting(RunEntity::getRunId)
        .isEqualTo("run-a");
  }

  @Test
  @DisplayName("投递存储：认领是 CAS（同一条只会被一个线程拿到），结算带尝试次数前置条件")
  void claimIsCompareAndSetAndSettleRespectsAttemptCount() {
    start();
    WebhookDeliveryRepository repository = context.getBean(WebhookDeliveryRepository.class);
    JpaWebhookDeliveryStore store =
        new JpaWebhookDeliveryStore(context.getBean(WebhookDeliveryRepository.class));

    assertThat(
            store.enqueue(
                delivery("whd_1", "run-1", WebhookDeliveryStatus.PENDING, NOW.minusSeconds(1))))
        .isTrue();
    // 同一运行第二次入队：唯一约束挡住，返回 false（启动补偿会反复尝试同一批）。
    assertThat(
            store.enqueue(
                delivery("whd_2", "run-1", WebhookDeliveryStatus.PENDING, NOW.minusSeconds(1))))
        .isFalse();
    assertThat(repository.count()).isEqualTo(1);

    List<WebhookDelivery> first = store.claimDue(NOW, 10, Duration.ofSeconds(30));
    assertThat(first).hasSize(1);
    assertThat(first.get(0).status()).isEqualTo(WebhookDeliveryStatus.DISPATCHING);

    // 第二次认领：状态已不在 PENDING|RETRYING，拿不到。
    assertThat(store.claimDue(NOW, 10, Duration.ofSeconds(30))).isEmpty();

    // 结算：尝试次数不符（认领时是 0，这里传 5）→ CAS 失败。
    assertThat(
            store.settle(
                "whd_1",
                5,
                WebhookDeliveryStatus.DISPATCHING,
                WebhookDeliveryStatus.DELIVERED,
                1,
                null,
                200,
                null,
                NOW))
        .isFalse();
    // 正确的尝试次数 → 成功。
    assertThat(
            store.settle(
                "whd_1",
                0,
                WebhookDeliveryStatus.DISPATCHING,
                WebhookDeliveryStatus.DELIVERED,
                1,
                null,
                200,
                null,
                NOW))
        .isTrue();
    assertThat(store.find("whd_1"))
        .get()
        .extracting(WebhookDelivery::status)
        .isEqualTo(WebhookDeliveryStatus.DELIVERED);
  }

  @Test
  @DisplayName("重放：只有 DEAD_LETTER / FAILED_SANDBOX 能回到 PENDING 且尝试次数归零")
  void replayOnlyAppliesToDeadLetterOrSandboxDenied() {
    start();
    JpaWebhookDeliveryStore store =
        new JpaWebhookDeliveryStore(context.getBean(WebhookDeliveryRepository.class));

    store.enqueue(delivery("whd_dead", "run-dead", WebhookDeliveryStatus.DEAD_LETTER, NOW));
    store.enqueue(delivery("whd_ok", "run-ok", WebhookDeliveryStatus.DELIVERED, NOW));

    assertThat(store.replay("whd_dead", NOW)).isTrue();
    WebhookDelivery replayed = store.find("whd_dead").orElseThrow();
    assertThat(replayed.status()).isEqualTo(WebhookDeliveryStatus.PENDING);
    assertThat(replayed.attemptCount()).isZero();
    assertThat(replayed.lastError()).isNull();

    // 已送达的记录不可重放（否则会出现「同一结论被投递两次」）。
    assertThat(store.replay("whd_ok", NOW)).isFalse();
    assertThat(store.find("whd_ok").orElseThrow().status())
        .isEqualTo(WebhookDeliveryStatus.DELIVERED);
  }

  @Test
  @DisplayName("证据存储：按 buildId / caseId 查询，artifact_id 唯一，作用域必填")
  void evidenceQueriesAreScopedAndArtifactIsUnique() {
    start();
    JpaTestEvidenceStore store =
        new JpaTestEvidenceStore(context.getBean(TestEvidenceRepository.class));

    TestEvidence first =
        store.insert(evidence("ev_1", "art_1", "B-1001", "C-42", null, EvidenceType.JUNIT_XML));
    store.insert(evidence("ev_2", "art_2", "B-1001", "C-43", null, EvidenceType.SCREENSHOT));
    store.insert(evidence("ev_3", "art_3", "B-2002", "C-99", "default", EvidenceType.LOG_BUNDLE));

    assertThat(first.buildId()).isEqualTo("B-1001");
    assertThat(store.findByBuildId("default", "local", "B-1001", 10))
        .extracting(TestEvidence::evidenceId)
        .containsExactlyInAnyOrder("ev_1", "ev_2");
    assertThat(store.query("default", "local", null, null, "C-42", 10))
        .extracting(TestEvidence::evidenceId)
        .containsExactly("ev_1");
    // 作用域隔离：换个项目查同一 buildId 什么也查不到。
    assertThat(store.findByBuildId("other", "local", "B-1001", 10)).isEmpty();

    assertThatThrownBy(
            () ->
                store.insert(
                    evidence("ev_4", "art_1", "B-1001", "C-42", null, EvidenceType.DIFF_REPORT)))
        .isInstanceOf(com.qualityos.core.artifact.ArtifactConflictException.class);
  }

  @Test
  @DisplayName("PostgreSQL V27：所有 Instant 列都是 TIMESTAMPTZ，BIGINT 只用于 size_bytes")
  void postgresqlV27UsesTimestamptzForInstantColumns() throws Exception {
    String sql =
        Files.readString(
            Path.of(
                "src/main/resources/db/migration/postgresql/V27__async_runs_webhooks_and_evidence.sql"));

    assertThat(sql).contains("heartbeat_at TIMESTAMPTZ");
    assertThat(sql).contains("next_retry_at    TIMESTAMPTZ");
    assertThat(sql).contains("created_at       TIMESTAMPTZ");
    assertThat(sql).contains("updated_at       TIMESTAMPTZ");
    // 时间列绝不能用 BIGINT 存（Hibernate 按 Timestamp 绑定，库里是长整型会读写不一致）。
    assertThat(sql).doesNotContain("heartbeat_at BIGINT");
    assertThat(sql).doesNotContain("next_retry_at BIGINT");
    assertThat(sql).doesNotContain("created_at BIGINT");
    // BIGINT 只能出现在 size_bytes。
    assertThat(sql).contains("size_bytes       BIGINT");
    assertThat(sql).contains("CREATE UNIQUE INDEX IF NOT EXISTS uk_runs_project_env_idempotency");
    assertThat(sql).contains("WHERE idempotency_key IS NOT NULL");
  }

  @Test
  @DisplayName("RunRecord 往返：异步八列与保留模式逐项保真")
  void runRecordRoundTripKeepsAsyncColumns() {
    start();
    JpaRunStore store = new JpaRunStore(context.getBean(RunRepository.class));

    RunRecord record =
        new RunRecord(
            "run-async",
            "web:anonymous:qa",
            null,
            "qa",
            "web_async",
            RunMode.NORMAL,
            "alice",
            "trace",
            RunStatus.ACCEPTED,
            null,
            null,
            false,
            0,
            NOW,
            null,
            NOW.plusSeconds(600),
            null,
            NOW,
            null,
            null,
            "proj",
            "fat",
            "K1",
            "hash-1",
            "https://hub.example/webhooks/qos",
            "mr-1024",
            NOW,
            Integer.valueOf(600),
            Integer.valueOf(25),
            java.util.Map.of("X-Callback-Source", "ci"));
    store.insert(record);

    RunRecord reloaded = store.findById("run-async").orElseThrow();
    assertThat(reloaded.idempotencyKey()).isEqualTo("K1");
    assertThat(reloaded.requestHash()).isEqualTo("hash-1");
    assertThat(reloaded.callbackUrl()).isEqualTo("https://hub.example/webhooks/qos");
    assertThat(reloaded.externalRef()).isEqualTo("mr-1024");
    assertThat(reloaded.heartbeatAt()).isEqualTo(NOW);
    assertThat(reloaded.timeoutSeconds()).isEqualTo(600);
    assertThat(reloaded.maxIterations()).isEqualTo(25);
    assertThat(reloaded.hasCallback()).isTrue();
    assertThat(reloaded.callbackHeaders()).containsEntry("X-Callback-Source", "ci");

    assertThat(store.touchHeartbeat("run-async", NOW.plusSeconds(15))).isTrue();
    assertThat(store.findById("run-async").orElseThrow().heartbeatAt())
        .isEqualTo(NOW.plusSeconds(15));
  }

  @Test
  @DisplayName("心跳对账：心跳过期或缺失的 RUNNING 收敛为 FAILED，新鲜心跳的不动")
  void reconcileOrphanedRunsUsesHeartbeatCutoff() {
    start();
    JpaRunStore store = new JpaRunStore(context.getBean(RunRepository.class));

    insertRun(store, "run-null-heartbeat", RunStatus.RUNNING, null);
    insertRun(store, "run-stale", RunStatus.RUNNING, NOW.minusSeconds(600));
    insertRun(store, "run-fresh", RunStatus.RUNNING, NOW.minusSeconds(5));
    insertRun(store, "run-accepted", RunStatus.ACCEPTED, null);

    List<RunRecord> reconciled =
        store.reconcileOrphanedRunsReturningRecords(
            NOW, "RESTART_INTERRUPTED", "服务重启导致运行中断", NOW.minusSeconds(60));

    assertThat(reconciled)
        .extracting(RunRecord::runId)
        .containsExactlyInAnyOrder("run-null-heartbeat", "run-stale", "run-accepted");
    assertThat(store.findById("run-null-heartbeat").orElseThrow().status())
        .isEqualTo(RunStatus.FAILED);
    assertThat(store.findById("run-null-heartbeat").orElseThrow().terminalReason())
        .isEqualTo("RESTART_INTERRUPTED");
    // 心跳新鲜：可能是另一实例正持有它（多实例滚动重启），不能误杀。
    assertThat(store.findById("run-fresh").orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
  }

  @Test
  @DisplayName("终态补偿候选：只返回带 callback_url 的终态运行")
  void terminalRunsPendingCallbackFiltersByCallbackUrl() {
    start();
    JpaRunStore store = new JpaRunStore(context.getBean(RunRepository.class));
    insertRun(store, "run-done-cb", RunStatus.COMPLETED, NOW, "https://hub/cb");
    insertRun(store, "run-done-nocb", RunStatus.COMPLETED, NOW, null);
    insertRun(store, "run-running-cb", RunStatus.RUNNING, NOW, "https://hub/cb");

    assertThat(store.findTerminalRunsPendingCallback(10))
        .extracting(RunRecord::runId)
        .containsExactly("run-done-cb");
  }

  @Test
  @DisplayName("终态补偿候选：过滤已有投递记录，最老 100 条已投递历史不会挡住新的缺失记录")
  void terminalRunsPendingCallbackSkipsExistingDeliveriesAndPagesPastHundred() {
    start();
    JpaRunStore store = new JpaRunStore(context.getBean(RunRepository.class));
    JpaWebhookDeliveryStore deliveries =
        new JpaWebhookDeliveryStore(context.getBean(WebhookDeliveryRepository.class));

    for (int i = 0; i < 101; i++) {
      String runId = "run-delivered-" + i;
      insertRun(store, runId, RunStatus.COMPLETED, NOW.minusSeconds(1000L - i), "https://hub/cb");
      assertThat(
              deliveries.enqueue(
                  delivery(
                      "whd-" + runId,
                      runId,
                      WebhookDeliveryStatus.DELIVERED,
                      NOW.minusSeconds(900))))
          .isTrue();
    }
    insertRun(store, "run-missing-newest", RunStatus.COMPLETED, NOW, "https://hub/cb");

    assertThat(store.findTerminalRunsPendingCallback(100))
        .extracting(RunRecord::runId)
        .containsExactly("run-missing-newest");
  }

  @Test
  @DisplayName("PostgreSQL V27：两张新表的 env 列宽与 V25/JPA 一致（VARCHAR(64)）")
  void postgresqlV27EnvColumnsMatchJpaLength() throws Exception {
    String sql =
        Files.readString(
            Path.of(
                "src/main/resources/db/migration/postgresql/V27__async_runs_webhooks_and_evidence.sql"));

    assertThat(sql).containsPattern("env\\s+VARCHAR\\(64\\)\\s+NOT NULL DEFAULT 'local'");
    assertThat(sql).doesNotContain("VARCHAR(32)  NOT NULL DEFAULT 'local'");
    java.util.regex.Matcher matcher =
        java.util.regex.Pattern.compile("env\\s+VARCHAR\\(64\\)").matcher(sql);
    int matches = 0;
    while (matcher.find()) {
      matches++;
    }
    assertThat(matches).isEqualTo(2);
  }

  @Test
  @DisplayName("ArtifactCategory：TEST_EVIDENCE 是永久类，不属于临时清理集合")
  void testEvidenceIsPermanentOnly() {
    assertThat(ArtifactCategory.TEST_EVIDENCE.isPermanentOnly()).isTrue();
    assertThat(ArtifactCategory.temporaryCategories())
        .doesNotContain(ArtifactCategory.TEST_EVIDENCE)
        .contains(
            ArtifactCategory.TOOL_RESULT_CACHE,
            ArtifactCategory.TASK_SNAPSHOT,
            ArtifactCategory.PREFLIGHT_ARTIFACT);
    assertThat(ArtifactRetentionMode.parse(null)).isEqualTo(ArtifactRetentionMode.TEMPORARY);
    assertThat(ArtifactRetentionMode.parse("PERMANENT")).isEqualTo(ArtifactRetentionMode.PERMANENT);
    assertThat(EvidenceType.parse("junit_xml")).isEqualTo(EvidenceType.JUNIT_XML);
    assertThat(EvidenceType.parse("nope")).isNull();
  }

  private static WebhookDelivery delivery(
      String deliveryId, String runId, WebhookDeliveryStatus status, Instant nextRetryAt) {
    return new WebhookDelivery(
        deliveryId,
        runId,
        "default",
        "local",
        "https://hub.example/webhooks/qos",
        Map.of("X-Callback-Source", "ci"),
        "{\"status\":\"COMPLETED\"}",
        status,
        0,
        5,
        nextRetryAt,
        null,
        null,
        NOW.minusSeconds(60),
        NOW.minusSeconds(60));
  }

  private static TestEvidence evidence(
      String evidenceId,
      String artifactId,
      String buildId,
      String caseId,
      String runId,
      EvidenceType type) {
    return new TestEvidence(
        evidenceId,
        artifactId,
        "default",
        "local",
        runId,
        buildId,
        caseId,
        type,
        type.defaultMimeType(),
        128L,
        "sha-" + evidenceId,
        TestEvidence.BACKEND_LOCAL,
        "default/local/" + evidenceId,
        NOW);
  }

  private static RunEntity entity(String runId, String projectId, String env, String key) {
    RunEntity entity = new RunEntity();
    entity.setRunId(runId);
    entity.setSessionId("web:anonymous:qa");
    entity.setProfileName("qa");
    entity.setEntryPoint("web_async");
    entity.setMode(RunMode.NORMAL.name());
    entity.setStatus(RunStatus.ACCEPTED.name());
    entity.setLastSeq(0L);
    entity.setAcceptedAt(NOW);
    entity.setDeadlineAt(NOW.plusSeconds(60));
    entity.setUpdatedAt(NOW);
    entity.setProjectId(projectId);
    entity.setEnv(env);
    entity.setIdempotencyKey(key);
    entity.setTimeoutSeconds(60);
    entity.setMaxIterations(10);
    entity.insertAsNew();
    return entity;
  }

  private static void insertRun(
      JpaRunStore store, String runId, RunStatus status, Instant heartbeat) {
    insertRun(store, runId, status, heartbeat, null);
  }

  private static void insertRun(
      JpaRunStore store, String runId, RunStatus status, Instant heartbeat, String callbackUrl) {
    RunRecord record =
        new RunRecord(
            runId,
            "web:anonymous:qa",
            null,
            "qa",
            "web_async",
            RunMode.NORMAL,
            "alice",
            "trace",
            status,
            null,
            null,
            false,
            1,
            NOW.minusSeconds(120),
            NOW.minusSeconds(119),
            NOW.plusSeconds(600),
            status.isTerminal() ? NOW.minusSeconds(1) : null,
            NOW.minusSeconds(1),
            null,
            null,
            "default",
            "local",
            "K-" + runId,
            "hash",
            callbackUrl,
            null,
            heartbeat,
            Integer.valueOf(600),
            Integer.valueOf(20),
            java.util.Map.of());
    store.insert(record);
  }
}

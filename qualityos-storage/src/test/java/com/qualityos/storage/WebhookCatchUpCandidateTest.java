package com.qualityos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.storage.webhook.JpaWebhookDeliveryStore;
import com.qualityos.storage.webhook.WebhookDeliveryRepository;
import java.nio.file.Path;
import java.time.Instant;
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

/**
 * PRD-Q05 / FR-004 回归：启动补偿候选必须<b>只</b>返回「还没有回调记录」的终态运行。
 *
 * <p>{@link com.qualityos.core.run.RunStore#findTerminalRunsPendingCallback} 的契约写得很清楚——「终态运行里带
 * {@code callback_url} 但<b>还没有回调记录</b>的那些」。启动补偿（{@code WebhookConfiguration#webhookStartupCatchUp}）
 * 依赖这一条：它取一批候选，逐条自查投递记录后补建，因此候选集本身必须已经把「已有记录」排除掉。
 *
 * <p>若候选集只按 {@code finishedAt asc} 取前 N 条、不排除已有记录，那么当库里已有超过 N 条带回调的历史终态行时，
 * <b>较新的</b>「终态已落库、回调未写入即崩」的那一条永远排不进这一批窗口——补偿形同没有，CI 侧只能等到超时。
 */
class WebhookCatchUpCandidateTest {

  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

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
                    + tempDir.resolve("qualityos-catchup-" + DB_SEQ.incrementAndGet() + ".db"),
                "spring.datasource.hikari.data-source-properties.journal_mode=WAL",
                "spring.datasource.hikari.data-source-properties.busy_timeout=5000",
                "spring.jpa.database-platform=org.hibernate.community.dialect.SQLiteDialect",
                "spring.flyway.locations=classpath:db/migration/{vendor}",
                "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP")
            .run();
    return context;
  }

  @Test
  @DisplayName("补偿候选排除已有投递记录的运行：否则历史回调行多到超过批大小后，崩溃窗口错过的那条永远补不上")
  void pendingCallbackCandidatesExcludeRunsThatAlreadyHaveADelivery() {
    start();
    JpaRunStore runStore = new JpaRunStore(context.getBean(RunRepository.class));
    WebhookDeliveryRepository deliveries = context.getBean(WebhookDeliveryRepository.class);
    JpaWebhookDeliveryStore deliveryStore = new JpaWebhookDeliveryStore(deliveries);

    // 模拟「已经正常回调过很久」的部署：批大小（默认 100）以上的历史终态行，每条都已有投递记录。
    int historical = 120;
    for (int i = 0; i < historical; i++) {
      String runId = "run-history-" + i;
      // finishedAt 越早，排序越靠前——历史行必然占满「前 N 条」。
      Instant finishedAt = NOW.minusSeconds(10_000L - i);
      insertTerminal(runStore, runId, finishedAt);
      deliveryStore.enqueue(
          new WebhookDelivery(
              "whd_" + runId,
              runId,
              "default",
              "local",
              "https://hub.example/webhooks/qos",
              Map.of(),
              "{\"runId\":\"" + runId + "\"}",
              WebhookDeliveryStatus.DELIVERED,
              1,
              5,
              finishedAt,
              200,
              null,
              finishedAt,
              finishedAt));
    }

    // 崩溃窗口：终态已落库，回调记录还没写进去（比所有历史行都新）。
    String crashedRunId = "run-crash-window";
    insertTerminal(runStore, crashedRunId, NOW.minusSeconds(1));

    // 补偿按批取候选（上限 100）。契约要求候选集里只出现「还没有回调记录」的行。
    List<RunRecord> candidates = runStore.findTerminalRunsPendingCallback(100);

    assertThat(candidates)
        .as("已投递过的历史行不该占用补偿窗口；崩溃窗口漏掉的那条必须在候选里")
        .extracting(RunRecord::runId)
        .contains(crashedRunId)
        .doesNotContain("run-history-0");
  }

  @Test
  @DisplayName("全部已有记录时空候选：补偿不能反复取回已投递过的行空转")
  void fullyDeliveredHistoryYieldsNoCandidates() {
    start();
    JpaRunStore runStore = new JpaRunStore(context.getBean(RunRepository.class));
    WebhookDeliveryRepository deliveries = context.getBean(WebhookDeliveryRepository.class);
    JpaWebhookDeliveryStore deliveryStore = new JpaWebhookDeliveryStore(deliveries);

    for (int i = 0; i < 3; i++) {
      String runId = "run-done-" + i;
      insertTerminal(runStore, runId, NOW.minusSeconds(100L - i));
      deliveryStore.enqueue(
          new WebhookDelivery(
              "whd_" + runId,
              runId,
              "default",
              "local",
              "https://hub.example/webhooks/qos",
              Map.of(),
              "{}",
              WebhookDeliveryStatus.DELIVERED,
              1,
              5,
              NOW,
              200,
              null,
              NOW,
              NOW));
    }

    assertThat(runStore.findTerminalRunsPendingCallback(100)).as("已有投递记录的终态运行不是「待补偿」").isEmpty();
  }

  private static void insertTerminal(JpaRunStore store, String runId, Instant finishedAt) {
    store.insert(
        new RunRecord(
            runId,
            "web:anonymous:qa",
            null,
            "qa",
            "web_async",
            RunMode.NORMAL,
            "alice",
            "trace",
            RunStatus.COMPLETED,
            null,
            null,
            false,
            1,
            finishedAt.minusSeconds(60),
            finishedAt.minusSeconds(59),
            finishedAt.plusSeconds(540),
            finishedAt,
            finishedAt,
            null,
            null,
            "default",
            "local",
            "K-" + runId,
            "hash",
            "https://hub.example/webhooks/qos",
            null,
            finishedAt,
            Integer.valueOf(600),
            Integer.valueOf(20),
            Map.of()));
  }
}

package com.qualityos.boot.webhook;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.run.RunSummaryReader;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.core.webhook.WebhookDeliveryStore;
import com.qualityos.core.webhook.WebhookPayloadBuilder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;

/** PRD-Q05：启动回调补偿的分页扫描回归。 */
class WebhookStartupCatchUpTest {

  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

  @Test
  @DisplayName("补偿按页扫描：超过单批 100 条仍能继续补建，直到查询返回空")
  void catchUpPagesBeyondSingleBatch() throws Exception {
    RunStore runStore = mock(RunStore.class);
    WebhookDeliveryStore deliveryStore = mock(WebhookDeliveryStore.class);
    List<RunRecord> first = records("run-page1-", 100);
    List<RunRecord> second = records("run-page2-", 5);
    when(runStore.findTerminalRunsPendingCallback(100)).thenReturn(first, second, List.of());
    when(deliveryStore.findByRunId(any())).thenReturn(Optional.empty());
    when(deliveryStore.enqueue(any())).thenReturn(true);

    runner(runStore, deliveryStore).run(null);

    verify(deliveryStore, times(105)).enqueue(any());
    verify(runStore, times(3)).findTerminalRunsPendingCallback(anyInt());
  }

  @Test
  @DisplayName("已有投递记录跳过；入队失败不会死循环")
  void skipsExistingDeliveriesAndTerminatesOnFailures() throws Exception {
    RunStore runStore = mock(RunStore.class);
    WebhookDeliveryStore deliveryStore = mock(WebhookDeliveryStore.class);
    RunRecord existing = record("run-existing", NOW);
    RunRecord failing = record("run-failing", NOW.plusSeconds(1));
    RunRecord fresh = record("run-fresh", NOW.plusSeconds(2));
    // 查询侧已过滤已有投递；这里仍防御性返回同一批，模拟竞态或轻量替身。
    when(runStore.findTerminalRunsPendingCallback(100))
        .thenReturn(List.of(existing, failing, fresh));
    when(deliveryStore.findByRunId("run-existing"))
        .thenReturn(Optional.of(existingDelivery("run-existing")));
    when(deliveryStore.findByRunId("run-failing")).thenReturn(Optional.empty());
    when(deliveryStore.findByRunId("run-fresh")).thenReturn(Optional.empty());
    when(deliveryStore.enqueue(any()))
        .thenAnswer(
            invocation -> {
              WebhookDelivery delivery = invocation.getArgument(0);
              return !"run-failing".equals(delivery.runId());
            });

    runner(runStore, deliveryStore).run(null);

    verify(deliveryStore, never())
        .enqueue(
            org.mockito.ArgumentMatchers.argThat(
                delivery -> "run-existing".equals(delivery.runId())));
    verify(deliveryStore, times(1))
        .enqueue(
            org.mockito.ArgumentMatchers.argThat(
                delivery -> "run-failing".equals(delivery.runId())));
    verify(deliveryStore, times(1))
        .enqueue(
            org.mockito.ArgumentMatchers.argThat(delivery -> "run-fresh".equals(delivery.runId())));
  }

  private static ApplicationRunner runner(RunStore runStore, WebhookDeliveryStore deliveryStore) {
    WebhookConfiguration configuration = new WebhookConfiguration();
    @SuppressWarnings("unchecked")
    ObjectProvider<RunSummaryReader> summaries = mock(ObjectProvider.class);
    when(summaries.getIfAvailable()).thenReturn(null);
    WebhookPropertiesBinding binding =
        new WebhookPropertiesBinding(
            "test-secret", 5, List.of(Duration.ofSeconds(1)), 5000L, 15000L, 1000L, 60000L, 16);
    return configuration.webhookStartupCatchUp(
        runStore,
        deliveryStore,
        WebhookPayloadBuilder.withoutEvidence(),
        binding,
        Clock.fixed(NOW, ZoneOffset.UTC),
        summaries);
  }

  private static List<RunRecord> records(String prefix, int count) {
    List<RunRecord> rows = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      rows.add(record(prefix + i, NOW.minusSeconds(count - i)));
    }
    return rows;
  }

  private static RunRecord record(String runId, Instant finishedAt) {
    return new RunRecord(
        runId,
        "web:qa:qa",
        null,
        "qa",
        "web_async",
        RunMode.NORMAL,
        "alice",
        "trace",
        RunStatus.COMPLETED,
        "COMPLETED",
        null,
        false,
        1,
        finishedAt.minusSeconds(30),
        finishedAt.minusSeconds(30),
        finishedAt.plusSeconds(60),
        finishedAt,
        finishedAt,
        null,
        null,
        "default",
        "local",
        "K-" + runId,
        "hash",
        "https://hub.example/webhook",
        null,
        finishedAt,
        Integer.valueOf(60),
        Integer.valueOf(10),
        Map.of());
  }

  private static WebhookDelivery existingDelivery(String runId) {
    return new WebhookDelivery(
        "whd-" + runId,
        runId,
        "default",
        "local",
        "https://hub.example/webhook",
        Map.of(),
        "{}",
        WebhookDeliveryStatus.DELIVERED,
        1,
        5,
        null,
        200,
        null,
        NOW,
        NOW);
  }
}

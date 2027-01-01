package com.qualityos.core.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.artifact.EvidenceSummaryReader;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 验证 WebhookPayloadBuilder 在装配 RunAuditReader 时填充真实 promptTokens / completionTokens。 */
class WebhookPayloadTokenAggregationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int FIRST_PROMPT_TOKENS = 80;
  private static final int FIRST_COMPLETION_TOKENS = 20;
  private static final int FIRST_TOTAL_TOKENS = 100;
  private static final int SECOND_PROMPT_TOKENS = 40;
  private static final int SECOND_COMPLETION_TOKENS = 25;
  private static final int SECOND_TOTAL_TOKENS = 65;
  private static final int EXPECTED_PROMPT_TOKENS = 120;
  private static final int EXPECTED_COMPLETION_TOKENS = 45;

  @Test
  @DisplayName("装配 RunAuditReader 时，终态 Webhook 载荷聚合真实 promptTokens 与 completionTokens")
  void aggregatesRealTokenUsageFromAuditReader() throws Exception {
    Instant now = Instant.parse("2026-12-30T10:00:00Z");
    RunAuditReader auditReader =
        runId ->
            new RunAuditReader.RunAuditSnapshot(
                runId,
                List.of(
                    new RunAuditReader.LlmCallAuditRecord(
                        1L,
                        "sess-1",
                        runId,
                        true,
                        1,
                        "openai",
                        "gpt-4.1",
                        new Usage(FIRST_PROMPT_TOKENS, FIRST_COMPLETION_TOKENS, FIRST_TOTAL_TOKENS),
                        "trace-1",
                        true,
                        null,
                        120L,
                        now),
                    new RunAuditReader.LlmCallAuditRecord(
                        2L,
                        "sess-1",
                        runId,
                        true,
                        2,
                        "openai",
                        "gpt-4.1",
                        new Usage(
                            SECOND_PROMPT_TOKENS, SECOND_COMPLETION_TOKENS, SECOND_TOTAL_TOKENS),
                        "trace-1",
                        true,
                        null,
                        95L,
                        now)),
                List.of());
    WebhookPayloadBuilder builder =
        new WebhookPayloadBuilder(EvidenceSummaryReader.NONE, auditReader);

    String json =
        builder.build(
            "dlv-1", completedRecord(now), new RunSummary("run-webhook-1", 2, 2, 0, 1, 0), null);
    JsonNode root = MAPPER.readTree(json);
    JsonNode usage = root.path("usage");

    assertThat(usage.path("promptTokens").asInt()).isEqualTo(EXPECTED_PROMPT_TOKENS);
    assertThat(usage.path("completionTokens").asInt()).isEqualTo(EXPECTED_COMPLETION_TOKENS);
    assertThat(usage.path("llmCallCount").asInt()).isEqualTo(2);
    assertThat(usage.path("toolExecutedCount").asInt()).isEqualTo(1);
  }

  @Test
  @DisplayName("未装配 RunAuditReader 的兼容构造器仍输出 null token 字段，不破坏既有契约")
  void keepsNullTokensWhenAuditReaderNotWired() throws Exception {
    Instant now = Instant.parse("2026-12-30T10:00:00Z");
    WebhookPayloadBuilder builder = new WebhookPayloadBuilder(EvidenceSummaryReader.NONE);

    String json = builder.build("dlv-2", completedRecord(now), null, null);
    JsonNode usage = MAPPER.readTree(json).path("usage");

    assertThat(usage.has("promptTokens")).isTrue();
    assertThat(usage.path("promptTokens").isNull()).isTrue();
    assertThat(usage.has("completionTokens")).isTrue();
    assertThat(usage.path("completionTokens").isNull()).isTrue();
  }

  private static RunRecord completedRecord(Instant now) {
    return new RunRecord(
        "run-webhook-1",
        "sess-1",
        null,
        "qa-tester",
        "http-async",
        RunMode.NORMAL,
        "owner-1",
        "trace-1",
        RunStatus.COMPLETED,
        "COMPLETED",
        null,
        false,
        1L,
        now,
        now,
        now.plusSeconds(60),
        now,
        now,
        null,
        null,
        "demo",
        "fat",
        "idem-1",
        "hash-1",
        "https://callback.example.test/hook",
        "pr-42",
        now,
        60,
        10,
        Map.of());
  }
}

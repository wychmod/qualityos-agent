package com.qualityos.core.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qualityos.core.artifact.EvidenceSummaryReader;
import com.qualityos.core.run.DefaultSingleRunService;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunSummary;
import com.qualityos.core.run.SingleRunUsage;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/**
 * 回调载荷的唯一组装点（契约 §2）。
 *
 * <p>载荷在<b>受理终态的那一刻</b>组装并固化：重试与人工重放发的都是同一串字节，否则接收方验签会失败，或者两次投递给出 不同的结论。
 *
 * <p>两个字段刻意保留「没有就不出现」而不是补 {@code null}：{@code structuredOutput} 只在运行真的交付了合规 JSON 时出现， {@code
 * evidenceSummary} 只在有证据时出现。接收方据此可以区分「这次运行没有结构化输出」与「有，但内容恰好是空对象」。
 *
 * <p>键序固定：{@code deliveryId} → {@code runId} → … —— 固定顺序让接收方在排查时可以直接按字节比对两次投递。
 */
public final class WebhookPayloadBuilder {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final EvidenceSummaryReader evidenceReader;

  private final RunAuditReader auditReader;

  /**
   * @param evidenceReader 证据摘要读取口；null 表示本部署没有证据模块（载荷不带 {@code evidenceSummary}）
   */
  public WebhookPayloadBuilder(EvidenceSummaryReader evidenceReader) {
    this(evidenceReader, null);
  }

  /**
   * 完整装配：同时注入证据摘要与审计读取口，使回调载荷的 {@code usage.promptTokens / completionTokens} 返回真实聚合值。
   *
   * @param evidenceReader 证据摘要读取口；null 表示不带 {@code evidenceSummary}
   * @param auditReader 审计读取口；null 表示 token 字段维持 {@code null}（未统计）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：EvidenceSummaryReader 与 RunAuditReader 是注入的共享协作者，本类不返回它们。"
              + "撤销条件：新增暴露这些字段的 getter。")
  public WebhookPayloadBuilder(EvidenceSummaryReader evidenceReader, RunAuditReader auditReader) {
    this.evidenceReader = evidenceReader == null ? EvidenceSummaryReader.NONE : evidenceReader;
    this.auditReader = auditReader;
  }

  /** 只用 runId 的简化装配（无证据模块）。 */
  public static WebhookPayloadBuilder withoutEvidence() {
    return new WebhookPayloadBuilder(EvidenceSummaryReader.NONE);
  }

  /**
   * 组装回调载荷。
   *
   * @param deliveryId 投递标识（载荷与请求头同名，便于接收方按它去重）
   * @param record 已终态的运行记录
   * @param summary 运行摘要（035）；可为 null（未装配摘要读取口）
   * @param structuredOutput 已通过校验的结构化输出；null 表示不追加该键
   * @return 序列化后的 JSON 原文
   */
  public String build(
      String deliveryId,
      RunRecord record,
      RunSummary summary,
      com.fasterxml.jackson.databind.JsonNode structuredOutput) {
    ObjectNode payload = MAPPER.createObjectNode();
    payload.put("deliveryId", deliveryId);
    payload.put("runId", record.runId());
    payload.put("projectId", record.projectId());
    payload.put("env", record.env());
    payload.put("externalRef", record.externalRef());
    payload.put("status", record.status() == null ? null : record.status().name());
    payload.put("terminalReason", record.terminalReason());
    payload.put("finishedAt", record.finishedAt() == null ? null : record.finishedAt().toString());
    if (structuredOutput != null) {
      payload.set("structuredOutput", structuredOutput);
    }
    ArrayNode evidence = evidenceOf(record.runId());
    if (!evidence.isEmpty()) {
      payload.set("evidenceSummary", evidence);
    }
    ObjectNode usage = MAPPER.createObjectNode();
    SingleRunUsage aggregated = aggregateTokens(record.runId());
    putNullableInt(usage, "promptTokens", aggregated == null ? null : aggregated.promptTokens());
    putNullableInt(
        usage, "completionTokens", aggregated == null ? null : aggregated.completionTokens());
    if (summary == null) {
      usage.put("llmCallCount", 0);
      usage.put("toolExecutedCount", 0);
    } else {
      usage.put("llmCallCount", summary.llmCallCount());
      usage.put("attemptCount", summary.attemptCount());
      usage.put("toolExecutedCount", summary.toolExecutedCount());
    }
    payload.set("usage", usage);
    try {
      return MAPPER.writeValueAsString(payload);
    } catch (JsonProcessingException failure) {
      // 载荷字段全部来自受控值，序列化失败只可能是运行环境异常；抛出去让投递标记为失败，绝不发半截 JSON。
      throw new IllegalStateException("回调载荷序列化失败", failure);
    }
  }

  private SingleRunUsage aggregateTokens(String runId) {
    if (auditReader == null || runId == null || runId.isBlank()) {
      return null;
    }
    try {
      RunAuditReader.RunAuditSnapshot snapshot = auditReader.readByRunId(runId);
      if (snapshot == null || snapshot.llmCalls() == null || snapshot.llmCalls().isEmpty()) {
        return null;
      }
      return DefaultSingleRunService.aggregateUsage(snapshot.llmCalls());
    } catch (RuntimeException unreadable) {
      return null;
    }
  }

  private static void putNullableInt(ObjectNode node, String field, Integer value) {
    if (value == null) {
      node.putNull(field);
    } else {
      node.put(field, value);
    }
  }

  private ArrayNode evidenceOf(String runId) {
    ArrayNode items = MAPPER.createArrayNode();
    for (EvidenceSummaryReader.EvidenceSummaryItem item : evidenceReader.byRunId(runId)) {
      if (item == null) {
        continue;
      }
      ObjectNode node = MAPPER.createObjectNode();
      node.put("evidenceId", item.evidenceId());
      node.put("evidenceType", item.evidenceType());
      node.put("sha256", item.sha256());
      items.add(node);
    }
    return items;
  }
}

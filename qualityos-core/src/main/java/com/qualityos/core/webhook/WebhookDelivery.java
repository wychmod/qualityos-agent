package com.qualityos.core.webhook;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一条终态回调的投递记录（数据模型 §2 / PRD-Q05 键实体「WebhookDelivery」）。
 *
 * <p><b>载荷在受理时固化</b>：{@code payloadJson} 写入后不再随运行状态变化，重试与人工重放发的都是同一串字节——
 * 否则接收方验签会失败，或者收到一个与首次投递不一致的结论。
 *
 * <p>{@code headers} 只允许 {@code X-Callback-*} 白名单头（契约 §1）；它们随投递发出，但在 DTO 与日志里一律 打码，{@code GET
 * /api/v1/webhooks/deliveries} 只回头部名、不回值。
 *
 * @param deliveryId 投递标识（{@code whd_} + 20 位 hex）
 * @param runId 关联运行（表上有 UNIQUE，保证「恰好一条」）
 * @param projectId 作用域项目（投递线程据此打开 {@code ProjectContextHolder}）
 * @param env 作用域环境
 * @param callbackUrl 目标地址（已过受理期沙箱校验；投递前再校验一次）
 * @param headers 待发送的 {@code X-Callback-*} 头
 * @param payloadJson 已固化的回调载荷原文（签名针对这串字节）
 * @param status 当前投递状态
 * @param attemptCount 已发起的尝试次数
 * @param maxAttempts 最大尝试次数
 * @param nextRetryAt 下次可投递时刻；{@code DISPATCHING} 期间是租约到期时刻
 * @param lastHttpStatus 最近一次 HTTP 状态码（网络失败时为 {@code null}）
 * @param lastError 最近一次失败摘要（已脱敏、已 CRLF 净化）
 * @param createdAt 受理时刻
 * @param updatedAt 最近变更时刻
 */
public record WebhookDelivery(
    String deliveryId,
    String runId,
    String projectId,
    String env,
    String callbackUrl,
    Map<String, String> headers,
    String payloadJson,
    WebhookDeliveryStatus status,
    int attemptCount,
    int maxAttempts,
    Instant nextRetryAt,
    Integer lastHttpStatus,
    String lastError,
    Instant createdAt,
    Instant updatedAt) {

  public WebhookDelivery {
    if (deliveryId == null || deliveryId.isBlank()) {
      throw new IllegalArgumentException("deliveryId 不能为空");
    }
    if (runId == null || runId.isBlank()) {
      throw new IllegalArgumentException("runId 不能为空");
    }
    headers = headers == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(headers));
    if (status == null) {
      status = WebhookDeliveryStatus.PENDING;
    }
    if (maxAttempts < 1) {
      throw new IllegalArgumentException("maxAttempts 必须大于 0");
    }
    if (attemptCount < 0) {
      throw new IllegalArgumentException("attemptCount 不能为负");
    }
  }

  /** 是否已有结论（无需再投）。 */
  public boolean settled() {
    return status == WebhookDeliveryStatus.DELIVERED;
  }
}

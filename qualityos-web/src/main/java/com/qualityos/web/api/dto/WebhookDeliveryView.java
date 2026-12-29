package com.qualityos.web.api.dto;

import com.qualityos.core.webhook.WebhookDelivery;
import java.util.List;

/**
 * 投递记录的管理端视图（契约 §3）。
 *
 * <p><b>绝不回显原始回调头值</b>：只回头部名清单。调用方本来就知道自己配了什么头，回显的唯一作用是让凭据 / 内部 追踪 ID 通过一个只读接口再次流出。
 *
 * @param deliveryId 投递标识
 * @param runId 关联运行
 * @param projectId 作用域项目
 * @param env 作用域环境
 * @param status 当前状态
 * @param attemptCount 已尝试次数
 * @param maxAttempts 最大尝试次数
 * @param nextRetryAt 下次可投递时刻（ISO-8601；可为 null）
 * @param lastHttpStatus 最近一次 HTTP 状态码（可为 null）
 * @param lastError 最近一次失败摘要（已脱敏）
 * @param headerNames 回调头名清单（<b>不含值</b>）
 * @param createdAt 受理时刻
 * @param updatedAt 最近变更时刻
 */
public record WebhookDeliveryView(
    String deliveryId,
    String runId,
    String projectId,
    String env,
    String status,
    int attemptCount,
    int maxAttempts,
    String nextRetryAt,
    Integer lastHttpStatus,
    String lastError,
    List<String> headerNames,
    String createdAt,
    String updatedAt) {

  public WebhookDeliveryView {
    // 头名清单同样是不可变快照（视图一旦构造就不再随底层记录变化）。
    headerNames = headerNames == null ? List.of() : List.copyOf(headerNames);
  }

  /** 从领域记录投影（头只留名字）。 */
  public static WebhookDeliveryView from(WebhookDelivery delivery) {
    return new WebhookDeliveryView(
        delivery.deliveryId(),
        delivery.runId(),
        delivery.projectId(),
        delivery.env(),
        delivery.status().name(),
        delivery.attemptCount(),
        delivery.maxAttempts(),
        delivery.nextRetryAt() == null ? null : delivery.nextRetryAt().toString(),
        delivery.lastHttpStatus(),
        delivery.lastError(),
        delivery.headers().keySet().stream().sorted().toList(),
        delivery.createdAt() == null ? null : delivery.createdAt().toString(),
        delivery.updatedAt() == null ? null : delivery.updatedAt().toString());
  }
}

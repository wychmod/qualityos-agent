package com.qualityos.boot.webhook;

import com.qualityos.core.webhook.WebhookProperties;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code qualityos.webhooks.*} 的 Spring 绑定（契约 §5）。
 *
 * <p>分成「绑定记录」与「core 记录」两份而不是让 core 直接读配置：core 不认识 Spring，{@link WebhookProperties} 里 只有纯值；boot 负责把
 * {@code yaml} 的 {@code 5s, 15s, ...} 解析成 {@code List<Duration>} 并注入密钥。
 *
 * <p><b>密钥只在这一层出现</b>：它进 {@code SensitiveDataSanitizer} 与 {@code WebhookSigner}，不进任何 DTO、日志或 {@link
 * WebhookProperties#toString()}。
 *
 * @param signingSecret 共享签名密钥（环境变量占位；留空则投递失败快，绝不发无签名请求）
 * @param maxAttempts 最大尝试次数
 * @param backoffDelays 退避表
 * @param connectTimeoutMs 连接超时（毫秒）
 * @param readTimeoutMs 单次请求超时（毫秒）
 * @param pollIntervalMs 轮询间隔（毫秒）
 * @param claimLeaseMs 认领租约（毫秒）
 * @param batchSize 单轮认领条数
 */
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：backoffDelays 在紧凑构造器里已用 List.copyOf 复制成不可变表，返回它不会暴露任何可变状态。"
            + "撤销条件：改成直接返回调用方传入的原始列表。")
@ConfigurationProperties(prefix = "qualityos.webhooks")
public record WebhookPropertiesBinding(
    @DefaultValue("") String signingSecret,
    @DefaultValue("5") int maxAttempts,
    @DefaultValue List<Duration> backoffDelays,
    @DefaultValue("5000") long connectTimeoutMs,
    @DefaultValue("15000") long readTimeoutMs,
    @DefaultValue("1000") long pollIntervalMs,
    @DefaultValue("60000") long claimLeaseMs,
    @DefaultValue("16") int batchSize) {

  @org.springframework.boot.context.properties.bind.ConstructorBinding
  public WebhookPropertiesBinding {
    backoffDelays =
        (backoffDelays == null || backoffDelays.isEmpty())
            ? WebhookProperties.DEFAULT_BACKOFF
            : List.copyOf(backoffDelays);
    if (connectTimeoutMs <= 0) {
      throw new IllegalArgumentException("qualityos.webhooks.connect-timeout-ms 必须大于 0");
    }
    if (readTimeoutMs <= 0) {
      throw new IllegalArgumentException("qualityos.webhooks.read-timeout-ms 必须大于 0");
    }
  }

  /** 转成 core 的纯值记录。 */
  public WebhookProperties toCoreProperties() {
    return new WebhookProperties(
        signingSecret,
        maxAttempts,
        backoffDelays,
        Duration.ofMillis(connectTimeoutMs),
        Duration.ofMillis(readTimeoutMs),
        Duration.ofMillis(pollIntervalMs),
        Duration.ofMillis(claimLeaseMs),
        batchSize);
  }
}

package com.qualityos.core.webhook;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 回调投递配置（{@code qualityos.webhooks.*}，契约 §5）。
 *
 * <p>放在 core 而不是 boot：{@code WebhookDispatcher} 在 core，它需要读退避表与超时；boot 只负责把 {@code
 * application.yaml} 里的值搬进本记录。密钥本身<b>不</b>进本记录——它只在装配层被塞进 {@link WebhookSigner}，这样本对象可以安全地进日志与诊断。
 *
 * @param signingSecret 共享签名密钥（装配层注入；本记录不回显它，见 {@link #toString()}）
 * @param maxAttempts 最大尝试次数，默认 5
 * @param backoffDelays 每次失败后的退避间隔表（长度应 >= {@code maxAttempts - 1}，多出的忽略）
 * @param connectTimeout 建立连接超时，默认 5 秒
 * @param readTimeout 单次请求超时，默认 15 秒
 * @param pollInterval 轮询间隔，默认 1 秒
 * @param claimLease 认领租约：认领后多久未结算即可被再次认领，默认 60 秒
 * @param batchSize 单次巡检最多认领条数，默认 16
 */
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP",
    justification =
        "确认误报：backoffDelays 在紧凑构造器里已用 List.copyOf 复制成不可变表，返回它不会暴露任何可变状态。"
            + "撤销条件：改成直接返回调用方传入的原始列表。")
public record WebhookProperties(
    String signingSecret,
    int maxAttempts,
    List<Duration> backoffDelays,
    Duration connectTimeout,
    Duration readTimeout,
    Duration pollInterval,
    Duration claimLease,
    int batchSize) {

  /** 契约默认退避表。 */
  public static final List<Duration> DEFAULT_BACKOFF =
      List.of(
          Duration.ofSeconds(5),
          Duration.ofSeconds(15),
          Duration.ofSeconds(60),
          Duration.ofSeconds(300),
          Duration.ofSeconds(900));

  public WebhookProperties {
    maxAttempts = maxAttempts < 1 ? 5 : maxAttempts;
    backoffDelays =
        (backoffDelays == null || backoffDelays.isEmpty())
            ? DEFAULT_BACKOFF
            : List.copyOf(new ArrayList<>(backoffDelays));
    connectTimeout =
        (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero())
            ? Duration.ofSeconds(5)
            : connectTimeout;
    readTimeout =
        (readTimeout == null || readTimeout.isNegative() || readTimeout.isZero())
            ? Duration.ofSeconds(15)
            : readTimeout;
    pollInterval =
        (pollInterval == null || pollInterval.isNegative() || pollInterval.isZero())
            ? Duration.ofSeconds(1)
            : pollInterval;
    claimLease =
        (claimLease == null || claimLease.isNegative() || claimLease.isZero())
            ? Duration.ofSeconds(60)
            : claimLease;
    batchSize = batchSize < 1 ? 16 : batchSize;
  }

  /** 契约默认（无密钥）。 */
  public static WebhookProperties defaults() {
    return new WebhookProperties(
        "",
        5,
        DEFAULT_BACKOFF,
        Duration.ofSeconds(5),
        Duration.ofSeconds(15),
        Duration.ofSeconds(1),
        Duration.ofSeconds(60),
        16);
  }

  /**
   * 第 {@code attempt} 次尝试失败后的退避间隔（{@code attempt} 从 1 开始计，即「已经失败了几次」）。
   *
   * <p>表用完后取最后一档：显式配了 3 档却把 {@code max-attempts} 配成 5 时，宁可多等一会儿也不要把间隔塌成 0——退化成 0
   * 会让重试变成紧密循环，把对端直接打挂。
   */
  public Duration backoffAfter(int attempt) {
    int index = Math.max(0, attempt - 1);
    return backoffDelays.get(Math.min(index, backoffDelays.size() - 1));
  }

  /** 不回显密钥。 */
  @Override
  public String toString() {
    return "WebhookProperties[maxAttempts="
        + maxAttempts
        + ", backoffDelays="
        + backoffDelays
        + ", signingSecret="
        + (signingSecret == null || signingSecret.isBlank() ? "<unset>" : "<redacted>")
        + "]";
  }
}

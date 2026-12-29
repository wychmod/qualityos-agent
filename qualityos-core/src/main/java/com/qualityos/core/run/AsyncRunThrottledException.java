package com.qualityos.core.run;

/**
 * 异步并发槽位已满（PRD-Q05 / FR-002）：映射为 {@code 429 Too Many Requests} + {@code Retry-After}。
 *
 * <p><b>取值范围要收紧</b>：只有「全新运行」申请并发槽位失败才抛本异常。幂等重放（同键同体）在<b>取槽位之前</b>就返回已有 {@code
 * runId}，因此永远不会被限流——把限流放在幂等判定之前，会让 CI 的重试风暴把本该幂等返回的请求打成 429。
 *
 * <p>{@code retryAfterSeconds} 是本实现给出的建议重试间隔（秒），由 {@code GlobalExceptionHandler} 写进响应头；
 * 它只表达「多久之后大概率有槽位」，不承诺时限。
 */
public class AsyncRunThrottledException extends RuntimeException {

  /** 建议重试间隔的下界（秒），避免回 0 让调用方立刻打回来。 */
  public static final int MIN_RETRY_AFTER_SECONDS = 1;

  private final int retryAfterSeconds;
  private final String scope;

  public AsyncRunThrottledException(String message, int retryAfterSeconds, String scope) {
    super(message == null || message.isBlank() ? "异步运行并发已满" : message);
    this.retryAfterSeconds = Math.max(MIN_RETRY_AFTER_SECONDS, retryAfterSeconds);
    this.scope = scope == null || scope.isBlank() ? "global" : scope;
  }

  /** 建议的 {@code Retry-After} 秒数（恒 >= 1）。 */
  public int retryAfterSeconds() {
    return retryAfterSeconds;
  }

  /** 触发限流的范围：{@code global} 或 {@code project}。 */
  public String scope() {
    return scope;
  }
}

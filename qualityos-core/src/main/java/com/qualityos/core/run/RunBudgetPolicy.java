package com.qualityos.core.run;

import java.time.Duration;

/**
 * 分级执行预算与服务端封顶（PRD-Q05 / FR-001、FR-002）。
 *
 * <p><b>为什么要有封顶</b>：同步聊天时代的 60 秒 / 10 轮是硬编码常量，长任务只能靠改代码；一旦把上限变成「调用方可传参」而不设服务端封顶，
 * 任何一次误配或恶意请求都能把节点钉死在一小时的任务上。因此本记录同时承载「两个上限」与「异步侧默认值」，装配层按配置构造一次， 受理端只做比对、不做取舍。
 *
 * <p>超时与轮数都<b>只增不减地**校验**</b>：{@code null} 表示「沿用默认」（同步 60 秒 / Profile 的轮数上限），非 null 时必须落在 {@code
 * [1, cap]} 内，越界一律抛 {@link IllegalArgumentException}（Web 400，零运行行、零模型调用）。
 *
 * @param maxAsyncTimeoutSeconds 异步运行可申请的最长超时（秒），默认 1800（30 分钟）
 * @param maxIterations 迭代轮数硬上限，默认 50
 * @param heartbeatInterval 心跳刷新间隔，默认 15 秒
 * @param orphanTimeout 心跳阈值：超过该时长没有心跳的 {@code RUNNING} 行按孤儿处理，默认 60 秒
 * @param maxConcurrentAsyncGlobal 全局异步并发上限，默认 16
 * @param maxConcurrentAsyncPerProject 单项目异步并发上限，默认 4
 */
public record RunBudgetPolicy(
    int maxAsyncTimeoutSeconds,
    int maxIterations,
    Duration heartbeatInterval,
    Duration orphanTimeout,
    int maxConcurrentAsyncGlobal,
    int maxConcurrentAsyncPerProject) {

  /** 契约默认值：异步超时 1800 秒。 */
  public static final int DEFAULT_MAX_ASYNC_TIMEOUT_SECONDS = 1800;

  /** 契约默认值：轮数上限 50。 */
  public static final int DEFAULT_MAX_ITERATIONS = 50;

  /** 契约默认值：心跳间隔 15 秒。 */
  public static final Duration DEFAULT_HEARTBEAT_INTERVAL = Duration.ofSeconds(15);

  /** 契约默认值：孤儿阈值 60 秒。 */
  public static final Duration DEFAULT_ORPHAN_TIMEOUT = Duration.ofSeconds(60);

  /** 契约默认值：全局并发 16。 */
  public static final int DEFAULT_MAX_CONCURRENT_ASYNC_GLOBAL = 16;

  /** 契约默认值：单项目并发 4。 */
  public static final int DEFAULT_MAX_CONCURRENT_ASYNC_PER_PROJECT = 4;

  public RunBudgetPolicy {
    if (maxAsyncTimeoutSeconds < 1) {
      throw new IllegalArgumentException("qualityos.run.max-async-timeout-seconds 必须大于 0");
    }
    if (maxIterations < 1) {
      throw new IllegalArgumentException("qualityos.run.max-iterations 必须大于 0");
    }
    if (heartbeatInterval == null || heartbeatInterval.isNegative() || heartbeatInterval.isZero()) {
      throw new IllegalArgumentException("qualityos.run.heartbeat-interval 必须大于 0");
    }
    if (orphanTimeout == null || orphanTimeout.isNegative() || orphanTimeout.isZero()) {
      throw new IllegalArgumentException("qualityos.run.orphan-timeout 必须大于 0");
    }
    if (maxConcurrentAsyncGlobal < 1) {
      throw new IllegalArgumentException("qualityos.run.max-concurrent-async-global 必须大于 0");
    }
    if (maxConcurrentAsyncPerProject < 1) {
      throw new IllegalArgumentException("qualityos.run.max-concurrent-async-per-project 必须大于 0");
    }
    if (maxConcurrentAsyncPerProject > maxConcurrentAsyncGlobal) {
      throw new IllegalArgumentException(
          "qualityos.run.max-concurrent-async-per-project 不能大于 max-concurrent-async-global");
    }
  }

  /** 与契约一致的默认策略。 */
  public static RunBudgetPolicy defaults() {
    return new RunBudgetPolicy(
        DEFAULT_MAX_ASYNC_TIMEOUT_SECONDS,
        DEFAULT_MAX_ITERATIONS,
        DEFAULT_HEARTBEAT_INTERVAL,
        DEFAULT_ORPHAN_TIMEOUT,
        DEFAULT_MAX_CONCURRENT_ASYNC_GLOBAL,
        DEFAULT_MAX_CONCURRENT_ASYNC_PER_PROJECT);
  }

  /**
   * 校验调用方申请的预算是否在服务端封顶之内。
   *
   * <p>刻意<b>不</b>返回「收敛后的值」：静默把 3600 秒改成 1800 秒会让调用方以为拿到了自己申请的量，而实际提前超时；宁可 400 拒绝。
   *
   * @param requestedTimeoutSeconds 申请的异步超时（秒）；{@code null} 表示沿用默认
   * @param requestedMaxIterations 申请的轮数；{@code null} 表示沿用 Profile 默认
   * @throws IllegalArgumentException 越界（映射为 Web 400）
   */
  public void requireWithinCaps(Integer requestedTimeoutSeconds, Integer requestedMaxIterations) {
    if (requestedTimeoutSeconds != null) {
      if (requestedTimeoutSeconds < 1 || requestedTimeoutSeconds > maxAsyncTimeoutSeconds) {
        throw new IllegalArgumentException(
            "timeoutSeconds 必须在 1–" + maxAsyncTimeoutSeconds + " 秒之间");
      }
    }
    if (requestedMaxIterations != null) {
      if (requestedMaxIterations < 1 || requestedMaxIterations > maxIterations) {
        throw new IllegalArgumentException("maxIterations 必须在 1–" + maxIterations + " 之间");
      }
    }
  }

  /** 申请的异步超时（秒）；{@code null} 沿用协调器默认值。 */
  public Duration timeoutOf(Integer requestedTimeoutSeconds) {
    return requestedTimeoutSeconds == null
        ? null
        : Duration.ofSeconds(requestedTimeoutSeconds.longValue());
  }
}

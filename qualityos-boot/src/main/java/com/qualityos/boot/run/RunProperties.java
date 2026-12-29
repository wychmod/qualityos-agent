package com.qualityos.boot.run;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 运行时限与订阅队列容量（018），以及异步长任务的分级预算（PRD-Q05）。
 *
 * <p><b>所有新增字段都必须带 {@code @DefaultValue} 且绑成包装类型</b>：record 的原始类型在零配置部署下会被绑成 {@code 0} / {@code
 * false}，而不会报「未绑定」——心跳间隔变 0、并发上限变 0 这类故障在测试环境里完全看不出来，只在生产 表现为「所有异步请求 429」或「心跳永不刷新」。这里的做法是原始类型给
 * {@code @DefaultValue}、真正可缺省的语义用包装类型。
 *
 * <p>前缀保持既有的<b>单数</b> {@code qualityos.run}：{@code qualityos.runs} 这类复数写法会让既有部署的两项配置静默失效。
 *
 * @param defaultTimeout 同步运行的默认时限（既有）
 * @param subscriberQueueCapacity 事件订阅队列容量（既有）
 * @param maxAsyncTimeoutSeconds 异步运行可申请的最长超时（秒）
 * @param maxIterations 迭代轮数硬上限
 * @param heartbeatIntervalSeconds 心跳刷新间隔（秒）
 * @param orphanTimeoutSeconds 心跳孤儿阈值（秒）
 * @param maxConcurrentAsyncGlobal 全局异步并发上限
 * @param maxConcurrentAsyncPerProject 单项目异步并发上限
 */
@ConfigurationProperties(prefix = "qualityos.run")
public record RunProperties(
    @DefaultValue("60s") Duration defaultTimeout,
    @DefaultValue("256") int subscriberQueueCapacity,
    @DefaultValue("1800") int maxAsyncTimeoutSeconds,
    @DefaultValue("50") int maxIterations,
    @DefaultValue("15") int heartbeatIntervalSeconds,
    @DefaultValue("60") int orphanTimeoutSeconds,
    @DefaultValue("16") int maxConcurrentAsyncGlobal,
    @DefaultValue("4") int maxConcurrentAsyncPerProject) {

  /**
   * 规范构造必须显式标注 {@link ConstructorBinding}。
   *
   * <p>本记录有一个 2 参兼容重载（018 既有两项配置），Spring 无法自行判断该用哪个——不标注会直接启动失败 （{@code No default constructor
   * found}）。这条与 020 的 {@code Provider} 是同一个坑。
   */
  @org.springframework.boot.context.properties.bind.ConstructorBinding
  public RunProperties {
    if (defaultTimeout == null || defaultTimeout.isNegative() || defaultTimeout.isZero()) {
      throw new IllegalArgumentException("qualityos.run.default-timeout 必须大于 0");
    }
    if (subscriberQueueCapacity <= 0) {
      throw new IllegalArgumentException("qualityos.run.subscriber-queue-capacity 必须大于 0");
    }
    if (maxAsyncTimeoutSeconds <= 0) {
      throw new IllegalArgumentException("qualityos.run.max-async-timeout-seconds 必须大于 0");
    }
    if (maxIterations <= 0) {
      throw new IllegalArgumentException("qualityos.run.max-iterations 必须大于 0");
    }
    if (heartbeatIntervalSeconds <= 0) {
      throw new IllegalArgumentException("qualityos.run.heartbeat-interval-seconds 必须大于 0");
    }
    if (orphanTimeoutSeconds <= 0) {
      throw new IllegalArgumentException("qualityos.run.orphan-timeout-seconds 必须大于 0");
    }
    if (maxConcurrentAsyncGlobal <= 0) {
      throw new IllegalArgumentException("qualityos.run.max-concurrent-async-global 必须大于 0");
    }
    if (maxConcurrentAsyncPerProject <= 0) {
      throw new IllegalArgumentException("qualityos.run.max-concurrent-async-per-project 必须大于 0");
    }
    if (maxConcurrentAsyncPerProject > maxConcurrentAsyncGlobal) {
      throw new IllegalArgumentException(
          "qualityos.run.max-concurrent-async-per-project 不能大于 max-concurrent-async-global");
    }
  }

  /** 018 既有两项配置的兼容构造（其余取契约默认）。 */
  public RunProperties(Duration defaultTimeout, int subscriberQueueCapacity) {
    this(defaultTimeout, subscriberQueueCapacity, 1800, 50, 15, 60, 16, 4);
  }

  /** 分级预算策略（装配层转交给 core，core 不依赖 Spring 配置）。 */
  public com.qualityos.core.run.RunBudgetPolicy toBudgetPolicy() {
    return new com.qualityos.core.run.RunBudgetPolicy(
        maxAsyncTimeoutSeconds,
        maxIterations,
        Duration.ofSeconds(heartbeatIntervalSeconds),
        Duration.ofSeconds(orphanTimeoutSeconds),
        maxConcurrentAsyncGlobal,
        maxConcurrentAsyncPerProject);
  }
}

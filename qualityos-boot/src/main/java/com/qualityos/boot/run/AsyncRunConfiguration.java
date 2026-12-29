package com.qualityos.boot.run;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.run.AsyncRunService;
import com.qualityos.core.run.RunBudgetPolicy;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunStore;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 异步长任务的受理装配（PRD-Q05 / FR-002）。
 *
 * <p>执行器是<b>第三个</b>独立的虚拟线程执行器（前两个是 Agent 同步调用与产物清理），理由与它们相同： 一次长任务（最长 1800
 * 秒）不该占住同步入口的槽位，也不该让清理批次排在它后面。
 *
 * <p><b>不注册第二个 {@code TaskDecorator}</b>：{@code AsyncRunService} 用 {@code
 * RuntimeContextSnapshot.capture()} + {@code wrapRunnable} 显式传播，全容器仍只有 {@code ObservabilityConfig}
 * 那一个装饰器。
 *
 * <p>有界性：线程数不设上限（每任务一条虚拟线程，虚拟线程本身不是稀缺资源），真正的上限由 {@code RunBudgetPolicy} 的全局 /
 * 单项目信号量给出——那才是「同时跑多少个运行」的答案。
 */
@Configuration
public class AsyncRunConfiguration {

  private static final String THREAD_PREFIX = "qualityos-async-run-";

  @Bean(destroyMethod = "close")
  public ExecutorService asyncRunExecutor() {
    return new ThreadPoolExecutor(
        0,
        Integer.MAX_VALUE,
        60L,
        TimeUnit.SECONDS,
        new SynchronousQueue<>(),
        Thread.ofVirtual().name(THREAD_PREFIX, 0).factory());
  }

  @Bean
  public AsyncRunService asyncRunService(
      AgentService agentService,
      RunCoordinator runCoordinator,
      RunStore runStore,
      RunBudgetPolicy runBudgetPolicy,
      ExecutorService asyncRunExecutor,
      Clock clock) {
    return new AsyncRunService(
        agentService, runCoordinator, runStore, runBudgetPolicy, asyncRunExecutor, clock);
  }
}

package com.qualityos.boot.run;

import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.webhook.WebhookOutbox;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * 启动对账：把上次进程留下的 {@code ACCEPTED} / 心跳过期的 {@code RUNNING} 收敛成失败。
 *
 * <p>PRD-Q05 在此基础上补两件回调相关的事：
 *
 * <ol>
 *   <li>收敛时用「心跳阈值」判定 {@code RUNNING} 行——心跳还新鲜的可能正被另一实例持有（多实例滚动重启），不能误杀；
 *   <li>被收敛的行若带 {@code callback_url}，立即补一条待投递记录。否则这次运行对 CI 来说等于没有结论：既是 {@code
 *       FAILED(RESTART_INTERRUPTED)}，又永远不会回调。
 * </ol>
 *
 * <p>单条补建失败只记日志：对账本身已经改变了运行终态，回调记录写不进去的补偿由下一次启动的「终态补偿扫描」兜底。
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：RunStore / Clock / WebhookOutbox 是 Spring 注入的共享协作者，构造注入共享同一引用正是意图；"
            + "本类不返回它们。撤销条件：一旦新增暴露上述字段的 getter 或 public 字段，须重新评估。")
public class RunStartupReconciler implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(RunStartupReconciler.class);

  /** 心跳孤儿判定默认阈值（配置缺省时使用）。 */
  public static final Duration DEFAULT_ORPHAN_TIMEOUT = Duration.ofSeconds(60);

  private final RunStore runStore;
  private final Clock clock;
  private final Duration orphanTimeout;
  private final WebhookOutbox webhookOutbox;

  /** 018 / 034 既有装配：无心跳阈值、无回调。 */
  public RunStartupReconciler(RunStore runStore, Clock clock) {
    this(runStore, clock, null, null);
  }

  /**
   * PRD-Q05 完整装配。
   *
   * @param runStore 运行存储
   * @param clock 时钟
   * @param orphanTimeout 心跳阈值；{@code null} 取 {@link #DEFAULT_ORPHAN_TIMEOUT}
   * @param webhookOutbox 终态回调写入点；{@code null} 表示不产生回调
   */
  public RunStartupReconciler(
      RunStore runStore, Clock clock, Duration orphanTimeout, WebhookOutbox webhookOutbox) {
    this.runStore = runStore;
    this.clock = clock;
    this.orphanTimeout =
        (orphanTimeout == null || orphanTimeout.isNegative() || orphanTimeout.isZero())
            ? DEFAULT_ORPHAN_TIMEOUT
            : orphanTimeout;
    this.webhookOutbox = webhookOutbox == null ? WebhookOutbox.NONE : webhookOutbox;
  }

  @Override
  public void run(ApplicationArguments args) {
    Instant now = clock.instant();
    Instant cutoff = now.minus(orphanTimeout);
    List<RunRecord> reconciled =
        runStore.reconcileOrphanedRunsReturningRecords(
            now, "RESTART_INTERRUPTED", "服务重启导致运行中断", cutoff);
    LOG.info("启动收敛孤儿运行：count={} heartbeatCutoff={}", reconciled.size(), cutoff);
    int enqueued = 0;
    for (RunRecord record : reconciled) {
      if (record == null || !record.hasCallback()) {
        continue;
      }
      try {
        webhookOutbox.enqueueForTerminal(record, null);
        enqueued++;
      } catch (RuntimeException failure) {
        LOG.warn(
            "孤儿运行的回调记录补建失败（由下次启动的补偿扫描兜底）：runId={} error={}",
            safe(record.runId()),
            failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : safe(failure.getMessage()));
      }
    }
    if (enqueued > 0) {
      LOG.info("孤儿运行已补建终态回调：count={}", enqueued);
    }
  }

  /** CRLF 净化（保持字面量形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}

package com.qualityos.core.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.Session;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PRD-Q05 / FR-002 回归：受理之后、真正派发之前若抛异常，<b>并发槽位必须归还</b>。
 *
 * <p>四步顺序（预算封顶 → 幂等判定 → 并发闸门 → 受理并提交）里，闸门拿到的是全局与项目两把信号量的入场券。 这张券的释放点在 worker 的 {@code finally}——只有在
 * worker 真的被提交出去之后才存在。若在「闸门之后、提交之前」 抛异常（例如 {@code publishAccepted} 里的进度回写撞上 SQLite 写锁），券就既没交给
 * worker 也没人归还：
 *
 * <ol>
 *   <li>每次这种失败永久吃掉一格并发上限，积累到上限之后<b>所有</b>异步受理都返回 429，进程只能重启；
 *   <li>运行行已经受理并登记进活跃表，却永远没有 worker 去跑它——只能等截止时间被收成 {@code TIMED_OUT}， 而它真实的失败原因是写库异常。
 * </ol>
 *
 * <p>断言的是可观测的后果（可用券数量、运行终态），不是内部实现。
 */
class AsyncRunPermitLeakTest {

  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  /** 全局 2 / 单项目 2：两次失败就该把上限吃光，足以证明泄漏。 */
  private static final RunBudgetPolicy POLICY =
      new RunBudgetPolicy(1800, 50, Duration.ofSeconds(15), Duration.ofSeconds(60), 2, 2);

  @Test
  @DisplayName("publishAccepted 抛异常时归还槽位：否则两次失败后全局并发永久归零")
  void permitReleasedWhenPublishingAcceptedFails() {
    FlakyRunStore store = new FlakyRunStore();
    store.failNoteProgress = true;
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(64),
            CLOCK,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    Executor neverRun =
        command -> {
          throw new AssertionError("写库失败时不该派发 worker");
        };
    CountingExecutor counting = new CountingExecutor(neverRun);
    AsyncRunService service =
        new AsyncRunService(mock(AgentService.class), coordinator, store, POLICY, counting, CLOCK);

    Session session = new Session("s-1", "qa", "web", "alice");

    assertThatThrownBy(() -> submit(service, session, "k-1"))
        .as("底层写库失败必须如实抛出")
        .isInstanceOf(RuntimeException.class);

    assertThat(service.availableGlobalPermits())
        .as("失败一次就吃掉了全局上限的 1/2：第二次必然 429——这正是「跑一阵之后永久不再受理」的机制")
        .isEqualTo(2);

    // 第二次仍然不能因为第一次的失败而被限流（若已泄漏，这里会抛 AsyncRunThrottledException）。
    assertThatThrownBy(() -> submit(service, session, "k-2")).isInstanceOf(RuntimeException.class);
    assertThat(service.availableGlobalPermits()).isEqualTo(2);
    assertThat(counting.submitted.get()).as("失败路径不派发 worker").isZero();
  }

  @Test
  @DisplayName("受理后派发前失败：运行不能停在 ACCEPTED 等超时，必须收敛成失败")
  void runConvergesWhenPublishFails() {
    FlakyRunStore store = new FlakyRunStore();
    store.failNoteProgress = true;
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(64),
            CLOCK,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    AsyncRunService service =
        new AsyncRunService(
            mock(AgentService.class),
            coordinator,
            store,
            POLICY,
            new CountingExecutor(command -> {}),
            CLOCK);

    assertThatThrownBy(() -> submit(service, new Session("s-2", "qa", "web", "alice"), "k-3"))
        .isInstanceOf(RuntimeException.class);

    List<RunRecord> rows = List.copyOf(store.rows.values());
    assertThat(rows).hasSize(1);
    RunRecord record = rows.get(0);
    assertThat(record.status())
        .as("没人会跑它的运行不能假装还在排队：留在 ACCEPTED 只会被看门狗收成 TIMED_OUT")
        .isEqualTo(RunStatus.FAILED);
  }

  private static AsyncRunSubmitResult submit(AsyncRunService service, Session session, String key) {
    return service.submit(
        session,
        new AsyncRunRequest(key, "hash-" + key, "qa", "hi", 60, 5, null, Map.of(), null, null),
        "web_async",
        null);
  }

  /** 计数执行器：记录真的提交了几次；本身不执行（避免测试里跑 Agent）。 */
  private static final class CountingExecutor implements Executor {

    private final AtomicInteger submitted = new AtomicInteger();
    private final Executor delegate;

    private CountingExecutor(Executor delegate) {
      this.delegate = delegate;
    }

    @Override
    public void execute(Runnable command) {
      submitted.incrementAndGet();
      delegate.execute(command);
    }
  }

  /** 可注入「进度回写失败」的运行存储；其余语义照抄内存桩。 */
  private static final class FlakyRunStore implements RunStore {

    private final Map<String, RunRecord> rows = new LinkedHashMap<>();
    private boolean failNoteProgress;

    @Override
    public void insert(RunRecord record) {
      rows.put(record.runId(), record);
    }

    @Override
    public Optional<RunRecord> findById(String runId) {
      return Optional.ofNullable(rows.get(runId));
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      return true;
    }

    @Override
    public boolean transitionToTerminal(
        String runId,
        RunStatus terminalStatus,
        String terminalReason,
        String errorMessage,
        boolean partialOutputIncomplete,
        long lastSeq,
        Instant finishedAt) {
      RunRecord current = rows.get(runId);
      if (current == null || current.status().isTerminal()) {
        return false;
      }
      rows.put(
          runId,
          new RunRecord(
              current.runId(),
              current.sessionId(),
              current.parentRunId(),
              current.profileName(),
              current.entryPoint(),
              current.mode(),
              current.ownerPrincipalId(),
              current.traceId(),
              terminalStatus,
              terminalReason,
              errorMessage,
              partialOutputIncomplete,
              current.lastSeq(),
              current.acceptedAt(),
              current.startedAt(),
              current.deadlineAt(),
              finishedAt,
              finishedAt));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      if (failNoteProgress) {
        throw new IllegalStateException("SQLITE_BUSY: database is locked");
      }
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }
  }
}

package com.qualityos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.security.SensitiveDataSanitizer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class RunCoordinatorTest {

  @Test
  void singleTerminalWinsAndRepeatCancelIsIdempotent() throws Exception {
    MemoryStore store = new MemoryStore();
    List<RunEvent> events = new CopyOnWriteArrayList<>();
    RunEventBus bus = new RunEventBus(8);
    MutableClock clock = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            bus,
            clock,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "s", "agent", "web_stream", RunMode.NORMAL, "user-a", "trace", null, null));
    bus.subscribe(
        runId,
        new RunEventSubscriber() {
          @Override
          public boolean offer(RunEvent event) {
            events.add(event);
            return true;
          }

          @Override
          public void closeOnOverflow() {}

          @Override
          public void close() {}
        });
    coordinator.publishAccepted(runId);
    CountDownLatch started = new CountDownLatch(1);
    Thread worker =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (RunContext.Scope ignored = RunContext.open(coordinator.context(runId))) {
                    coordinator.bindWorker(runId, Thread.currentThread());
                    coordinator.markRunning(runId);
                    started.countDown();
                    try {
                      Thread.sleep(5_000);
                    } catch (InterruptedException interrupted) {
                      Thread.currentThread().interrupt();
                    }
                  }
                });
    assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
    RunCoordinator.CancelOutcome first = coordinator.cancel(runId);
    RunCoordinator.CancelOutcome second = coordinator.cancel(runId);
    worker.join(2_000);
    assertThat(first.cancelAccepted()).isTrue();
    assertThat(first.alreadyTerminal()).isFalse();
    assertThat(first.record().status()).isEqualTo(RunStatus.CANCELLED);
    assertThat(second.alreadyTerminal()).isTrue();
    assertThat(second.record().status()).isEqualTo(RunStatus.CANCELLED);
    assertThat(events.stream().filter(event -> event.type() == RunEventType.RUN_TERMINAL))
        .hasSize(1);
    coordinator.close();
  }

  @Test
  void interruptedWaiterDoesNotThrowAndKeepsSingleTerminal() throws Exception {
    MemoryStore store = new MemoryStore();
    store.blockTerminalWrite();
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(8),
            new MutableClock(Instant.parse("2026-12-03T00:00:00Z")),
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "s", "agent", "web_stream", RunMode.NORMAL, "user-a", "trace", null, null));
    coordinator.publishAccepted(runId);
    coordinator.markRunning(runId);

    AtomicReference<Throwable> ownerFailure = new AtomicReference<>();
    Thread owner =
        Thread.ofVirtual()
            .start(
                () -> {
                  try {
                    coordinator.cancel(runId);
                  } catch (Throwable failure) {
                    ownerFailure.set(failure);
                  }
                });
    assertThat(store.terminalEntered.await(2, TimeUnit.SECONDS)).isTrue();

    // 模拟 token.cancel 中断工作线程后，工作线程以非 owner 身份进入 finish。
    AtomicReference<Throwable> workerFailure = new AtomicReference<>();
    AtomicReference<RunRecord> workerResult = new AtomicReference<>();
    Thread worker =
        Thread.ofVirtual()
            .start(
                () -> {
                  Thread.currentThread().interrupt();
                  try {
                    workerResult.set(
                        coordinator.fail(runId, new IllegalStateException("worker interrupted")));
                  } catch (Throwable failure) {
                    workerFailure.set(failure);
                  }
                });
    worker.join(2_000);
    assertThat(workerFailure.get()).isNull();
    assertThat(workerResult.get()).isNotNull();

    store.releaseTerminalWrite();
    owner.join(2_000);

    assertThat(ownerFailure.get()).isNull();
    assertThat(owner.isAlive()).isFalse();
    assertThat(worker.isAlive()).isFalse();
    assertThat(store.record.status()).isEqualTo(RunStatus.CANCELLED);
    assertThat(store.terminalWrites.get()).isEqualTo(1);
    coordinator.close();
  }

  @Test
  void heartbeatIsRefreshedOnlyAfterAnIntervalElapses() {
    MemoryStore store = new MemoryStore();
    MutableClock clock = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(8),
            clock,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    coordinator.installHeartbeat(Duration.ofSeconds(15));
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "s", "agent", "web_stream", RunMode.NORMAL, "user-a", "trace", null, null));
    coordinator.publishAccepted(runId);
    assertThat(coordinator.markRunning(runId)).isTrue();

    // 第一次刷新即建立水位：此刻 active 里有一条在跑的运行，心跳应写成当前时刻。
    coordinator.refreshHeartbeats();
    Instant first = coordinator.find(runId).orElseThrow().heartbeatAt();
    assertThat(first).as("首次刷新必须写入心跳").isEqualTo(clock.instant());

    // 未满一个间隔：水位未过，必须一次都不写（否则每次巡检都会打一遍库）。
    clock.advance(Duration.ofSeconds(5));
    coordinator.refreshHeartbeats();
    assertThat(coordinator.find(runId).orElseThrow().heartbeatAt()).as("未满间隔不得刷新").isEqualTo(first);

    // 满一个间隔：必须把心跳推到新时刻。
    clock.advance(Duration.ofSeconds(11));
    coordinator.refreshHeartbeats();
    Instant second = coordinator.find(runId).orElseThrow().heartbeatAt();
    assertThat(second).as("满间隔必须刷新").isEqualTo(clock.instant());
    assertThat(second).isAfter(first);

    coordinator.close();
  }

  @Test
  void queueTimeCountsTowardDeadline() {
    MemoryStore store = new MemoryStore();
    MutableClock clock = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(8),
            clock,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "s", "agent", "web_stream", RunMode.NORMAL, "user-a", "trace", null, null));
    coordinator.publishAccepted(runId);
    clock.advance(Duration.ofSeconds(25));
    assertThat(coordinator.markRunning(runId)).isTrue();
    clock.advance(Duration.ofSeconds(35));
    coordinator.sweepExpiredRuns();
    RunRecord record = coordinator.find(runId).orElseThrow();
    assertThat(record.status()).isEqualTo(RunStatus.TIMED_OUT);
    assertThat(record.terminalReason()).isEqualTo("DEADLINE_EXCEEDED");
    coordinator.sweepExpiredRuns();
    assertThat(store.terminalWrites.get()).isEqualTo(1);
    coordinator.close();
  }

  @Test
  void ruleFileTooLargeMapsToStableTerminalReason() {
    MemoryStore store = new MemoryStore();
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(8),
            new MutableClock(Instant.parse("2026-12-03T00:00:00Z")),
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "s", "agent", "web_stream", RunMode.NORMAL, "user-a", "trace", null, null));
    coordinator.publishAccepted(runId);

    RunRecord record =
        coordinator.fail(
            runId,
            new com.qualityos.core.context.ContextRuleFileTooLargeException("AGENTS.md", 1024));

    assertThat(record.status()).isEqualTo(RunStatus.FAILED);
    assertThat(record.terminalReason())
        .isEqualTo(com.qualityos.core.context.ContextRuleFileTooLargeException.ERROR_CODE);
    assertThat(record.errorMessage()).contains("AGENTS.md").contains("1024 bytes");
    coordinator.close();
  }

  @Test
  void missingRunRowDoesNotBreakLaterDeadlineSweeps() {
    MemoryStore store = new MemoryStore();
    MutableClock clock = new MutableClock(Instant.parse("2026-12-03T00:00:00Z"));
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(8),
            clock,
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    RunCoordinator.PreparedRun stale =
        coordinator.prepare(
            new RunCoordinator.Request(
                "s-stale", "agent", "web_stream", RunMode.NORMAL, "user-a", "trace", null, null),
            "run_stale");
    // 模拟受理事务回滚后残留的活跃句柄：运行行已不存在。
    store.record = null;
    coordinator.activate(stale);

    clock.advance(Duration.ofSeconds(61));
    coordinator.sweepExpiredRuns();

    String later =
        coordinator.accept(
            new RunCoordinator.Request(
                "s-later", "agent", "web_stream", RunMode.NORMAL, "user-a", "trace", null, null));
    clock.advance(Duration.ofSeconds(61));
    coordinator.sweepExpiredRuns();

    assertThat(coordinator.find(later).orElseThrow().status()).isEqualTo(RunStatus.TIMED_OUT);
    coordinator.close();
  }

  @Test
  void cancelledRunDoesNotExposeStructuredOutputInTerminalPayload() throws Exception {
    MemoryStore store = new MemoryStore();
    List<RunEvent> events = new CopyOnWriteArrayList<>();
    RunEventBus bus = new RunEventBus(8);
    RunCoordinator coordinator =
        new RunCoordinator(
            store,
            bus,
            new MutableClock(Instant.parse("2026-12-03T00:00:00Z")),
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                "s", "agent", "web_stream", RunMode.NORMAL, "user-a", "trace", null, null));
    bus.subscribe(
        runId,
        new RunEventSubscriber() {
          @Override
          public boolean offer(RunEvent event) {
            events.add(event);
            return true;
          }

          @Override
          public void closeOnOverflow() {}

          @Override
          public void close() {}
        });
    coordinator.publishAccepted(runId);
    coordinator.markRunning(runId);
    coordinator
        .context(runId)
        .structuredOutput(new ObjectMapper().readTree("{\"verdict\":\"PASS\"}"));

    coordinator.cancel(runId);

    RunEvent terminal =
        events.stream()
            .filter(event -> event.type() == RunEventType.RUN_TERMINAL)
            .findFirst()
            .orElseThrow();
    assertThat(terminal.payload()).doesNotContainKey("structuredOutput");
    coordinator.close();
  }

  private static final class MemoryStore implements RunStore {
    private RunRecord record;
    private final AtomicInteger terminalWrites = new AtomicInteger();
    private final AtomicInteger heartbeatWrites = new AtomicInteger();
    private CountDownLatch terminalEntered;
    private CountDownLatch terminalRelease;

    @Override
    public boolean touchHeartbeat(String runId, Instant heartbeatAt) {
      if (record == null || !record.runId().equals(runId)) {
        return false;
      }
      record = record.withHeartbeatAt(heartbeatAt);
      heartbeatWrites.incrementAndGet();
      return true;
    }

    void blockTerminalWrite() {
      terminalEntered = new CountDownLatch(1);
      terminalRelease = new CountDownLatch(1);
    }

    void releaseTerminalWrite() {
      if (terminalRelease != null) {
        terminalRelease.countDown();
      }
    }

    @Override
    public void insert(RunRecord next) {
      record = next;
    }

    @Override
    public Optional<RunRecord> findById(String runId) {
      return record != null && record.runId().equals(runId)
          ? Optional.of(record)
          : Optional.empty();
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      if (record == null || record.status() != RunStatus.ACCEPTED) {
        return false;
      }
      record =
          copy(
              record,
              RunStatus.RUNNING,
              null,
              record.errorMessage(),
              startedAt,
              record.finishedAt(),
              record.lastSeq(),
              false);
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
      if (terminalEntered != null) {
        terminalEntered.countDown();
        try {
          terminalRelease.await();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
      }
      if (record == null || record.status().isTerminal()) {
        return false;
      }
      record =
          copy(
              record,
              terminalStatus,
              terminalReason,
              errorMessage,
              record.startedAt(),
              finishedAt,
              lastSeq,
              partialOutputIncomplete);
      terminalWrites.incrementAndGet();
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      if (record != null && !record.status().isTerminal()) {
        record =
            copy(
                record,
                record.status(),
                record.terminalReason(),
                record.errorMessage(),
                record.startedAt(),
                null,
                lastSeq,
                partialOutputIncomplete);
      }
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    private static RunRecord copy(
        RunRecord current,
        RunStatus status,
        String reason,
        String errorMessage,
        Instant startedAt,
        Instant finishedAt,
        long lastSeq,
        boolean partial) {
      return new RunRecord(
          current.runId(),
          current.sessionId(),
          current.parentRunId(),
          current.profileName(),
          current.entryPoint(),
          current.mode(),
          current.ownerPrincipalId(),
          current.traceId(),
          status,
          reason,
          errorMessage,
          partial,
          lastSeq,
          current.acceptedAt(),
          startedAt,
          current.deadlineAt(),
          finishedAt,
          current.updatedAt());
    }
  }
}

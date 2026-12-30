package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseResult;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.SessionStore;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.eval.DeterministicEvalScorer;
import com.qualityos.eval.LlmJudgeEvalScorer;
import com.qualityos.eval.QaEvalEngineImpl;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 生产评测执行器（{@code SpringEvalCaseExecutor}）必须把每道题登记成一次真实运行。
 *
 * <p>引擎在虚拟线程里打开 {@link com.qualityos.core.run.RunContext} 后调执行器重放，执行器再交给 {@link
 * AgentService#process}。{@code AgentService} 看到「有运行上下文」就会走受理分支，向 {@link RunCoordinator}
 * 索要这次运行的句柄；执行器若不先受理，{@code markRunning} 会抛「运行不存在」，每道题都被记成 失败（分数恒 0、门禁永远 `GATE_FAILED`），且 `runs`
 * 表没有任何评测子运行行。
 */
class EvalCaseRunRegistrationTest {

  private static final Instant START = Instant.parse("2026-12-30T03:00:00Z");

  private static final String PROFILE = "qa";

  @Test
  @DisplayName("Q09 生产执行器把每道题登记成一次 EVAL 运行并成功跑完")
  void productionExecutorRegistersEachCaseRun() {
    RecordingRunStore runs = new RecordingRunStore();
    RunCoordinator coordinator =
        new RunCoordinator(
            runs,
            new RunEventBus(8),
            Clock.fixed(START, ZoneOffset.UTC),
            Duration.ofSeconds(60),
            new SensitiveDataSanitizer(List.of()),
            false);
    ProfileRegistry registry = new ProfileRegistry();
    registry.register(profile());
    ReActLoop loop = mock(ReActLoop.class);
    when(loop.runWithReason(any(), any(), any()))
        .thenReturn(new ReActLoop.ReActOutcome.Finished("ok"));
    AgentService agent = new AgentService(registry, loop, mock(SessionStore.class), coordinator);

    SpringEvalCaseExecutor executor =
        new SpringEvalCaseExecutor(
            new SingleProvider<>(agent),
            new SingleProvider<WorkflowEngine>(null),
            new SingleProvider<>(coordinator),
            1800);
    MemoryEvalStore store = new MemoryEvalStore();
    QaEvalEngineImpl engine =
        new QaEvalEngineImpl(
            store,
            store,
            new DeterministicEvalScorer(new EmptyAudits(), null),
            new LlmJudgeEvalScorer(null, null),
            executor,
            1);
    EvalDataset dataset =
        engine.importDataset(
            new EvalDataset(
                null, "order", "golden", "1.0", EvalTaskType.TEST_CASE_GEN, null, START),
            List.of(
                new EvalCase(
                    "case-1", null, "case-1", "prompt", null, null, List.of(), List.of(), List.of(),
                    null, null, null)));

    EvalRunDetail detail =
        engine.runEval(
            new EvalStartRequest(
                "order", "fat", dataset.datasetId(), "AGENT", PROFILE, null, null, null));

    EvalCaseResult result = detail.results().get(0);
    assertThat(result.failureReasons()).doesNotContain("运行不存在");
    assertThat(result.passed()).as("重放失败原因：%s", result.failureReasons()).isTrue();
    assertThat(runs.inserted()).hasSize(1);
    // 断言的是收尾后的行：受理时的行必然是 ACCEPTED，终态由协调器条件更新写回。
    RunRecord record = runs.byId(runs.inserted().get(0).runId());
    assertThat(record).isNotNull();
    assertThat(record.mode()).isEqualTo(RunMode.EVAL);
    assertThat(record.status()).isEqualTo(RunStatus.COMPLETED);
    // 单题时限来自 qualityos.run.max-async-timeout-seconds，而不是协调器的 60 秒默认值：
    // Q05 已取消同步时代的硬上限，长重放不能被判成 TIMED_OUT。
    assertThat(record.timeoutSeconds()).isEqualTo(1800);
    // 运行挂在自己的题号下，确定性评分按 childRunId 读审计才读得到。
    assertThat(record.runId()).isEqualTo(result.childRunId());
  }

  private static Profile profile() {
    return new Profile(
        PROFILE,
        "评测 Agent",
        new Profile.Identity(PROFILE, "你是测开助手。"),
        new Profile.ProviderRef("mock", "mock-chat", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  /** 只提供一个 Bean 的 ObjectProvider。 */
  private record SingleProvider<T>(T bean) implements ObjectProvider<T> {

    @Override
    public T getObject(Object... args) throws BeansException {
      return bean;
    }

    @Override
    public T getIfAvailable() {
      return bean;
    }

    @Override
    public T getIfUnique() {
      return bean;
    }

    @Override
    public T getObject() throws BeansException {
      return bean;
    }
  }

  private static final class EmptyAudits implements RunAuditReader {

    @Override
    public RunAuditSnapshot readByRunId(String runId) {
      return new RunAuditSnapshot(runId, List.of(), List.of());
    }
  }

  /** 只记录插入的运行行；其余迁移保持最小实现。 */
  private static final class RecordingRunStore implements RunStore {

    private final Map<String, RunRecord> rows = new ConcurrentHashMap<>(8);

    private final List<RunRecord> inserted = new java.util.concurrent.CopyOnWriteArrayList<>();

    private List<RunRecord> inserted() {
      return List.copyOf(inserted);
    }

    private RunRecord byId(String runId) {
      return runId == null ? null : rows.get(runId);
    }

    @Override
    public void insert(RunRecord record) {
      rows.put(record.runId(), record);
      inserted.add(record);
    }

    @Override
    public Optional<RunRecord> findById(String runId) {
      return Optional.ofNullable(rows.get(runId));
    }

    @Override
    public boolean markRunning(String runId, Instant startedAt) {
      RunRecord current = rows.get(runId);
      if (current == null || current.status() != RunStatus.ACCEPTED) {
        return false;
      }
      rows.put(runId, copy(current, RunStatus.RUNNING, null, null, current.finishedAt()));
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
      rows.put(runId, copy(current, terminalStatus, terminalReason, errorMessage, finishedAt));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      // 本用例只关心受理与终态。
    }

    @Override
    public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
      return 0;
    }

    private static RunRecord copy(
        RunRecord current, RunStatus status, String reason, String error, Instant finishedAt) {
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
          error,
          false,
          current.lastSeq(),
          current.acceptedAt(),
          current.startedAt(),
          current.deadlineAt(),
          finishedAt,
          current.updatedAt(),
          current.waitingRequestId(),
          current.suspendedStateJson(),
          current.projectId(),
          current.env(),
          current.idempotencyKey(),
          current.requestHash(),
          current.callbackUrl(),
          current.externalRef(),
          current.heartbeatAt(),
          current.timeoutSeconds(),
          current.maxIterations(),
          current.callbackHeaders());
    }
  }
}

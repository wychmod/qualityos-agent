package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.boot.workflow.AgentNodeInvoker;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.SessionStore;
import com.qualityos.workflow.WorkflowAgentCall;
import com.qualityos.workflow.WorkflowAgentOutcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 评测目标为 Q07 工作流时，工作流的 Agent 节点必须继承评测隔离并在自己的运行里执行。
 *
 * <p>{@code AgentNodeInvoker} 先受理一条子运行再调 {@link AgentService#process}，但若不把这条运行的上下文装到当前线程， {@code
 * AgentService} 会沿用外层评测运行的 runId：① 第一个节点收尾时就把外层评测运行置成终态，后续节点 {@code markRunning} 失败；② 子运行自身永远停在
 * {@code ACCEPTED}，被看门狗在 60 秒后误判 {@code TIMED_OUT}；③ 子运行被标成 {@code RunMode.NORMAL}，评测隔离（记忆提取、外发
 * Hook）在该节点内失效。
 */
class WorkflowNodeEvalIsolationTest {

  private static final Instant START = Instant.parse("2026-12-30T04:00:00Z");

  private static final String PROFILE = "qa-node";

  @Test
  @DisplayName("Q09 工作流 Agent 节点用自己的 EVAL 运行，且不改外层评测运行的终态")
  void workflowNodeRunsInsideItsOwnEvalRun() {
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
    AgentNodeInvoker invoker = new AgentNodeInvoker(agent, coordinator);

    String evalRunId =
        coordinator.accept(
            new RunCoordinator.Request(
                "eval-evc-outer",
                PROFILE,
                com.qualityos.core.eval.EvalRuns.ENTRY_POINT,
                RunMode.EVAL,
                null,
                "trace",
                null,
                null));
    coordinator.publishAccepted(evalRunId);

    AtomicReference<String> nodeRunId = new AtomicReference<>();
    WorkflowAgentOutcome outcome;
    try (com.qualityos.core.run.RunContext.Scope ignored =
        com.qualityos.core.run.RunContext.open(coordinator.context(evalRunId))) {
      outcome =
          invoker.invoke(
              new WorkflowAgentCall(
                  "wfr-1",
                  "node-1",
                  PROFILE,
                  null,
                  "请分析",
                  "trace",
                  "order",
                  "fat",
                  () -> false,
                  nodeRunId::set));
    }

    assertThat(outcome.success()).as(outcome.errorMessage()).isTrue();
    RunRecord child = runs.byId(nodeRunId.get());
    assertThat(child).as("节点子运行必须落库").isNotNull();
    assertThat(child.mode()).as("节点子运行必须继承评测隔离").isEqualTo(RunMode.EVAL);
    assertThat(child.status())
        .as("节点子运行必须收尾，不能停在 ACCEPTED 等看门狗误判超时")
        .isEqualTo(RunStatus.COMPLETED);
    assertThat(runs.byId(evalRunId).status()).as("外层评测运行不能被某个节点提前收尾").isEqualTo(RunStatus.ACCEPTED);
  }

  private static Profile profile() {
    return new Profile(
        PROFILE,
        "工作流节点夹具",
        new Profile.Identity(PROFILE, "你是测开助手。"),
        new Profile.ProviderRef("mock", "mock-chat", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  /** 只记录受理 / 运行 / 终态的最小运行库。 */
  private static final class RecordingRunStore implements RunStore {

    private final Map<String, RunRecord> rows = new ConcurrentHashMap<>(8);

    private final List<RunRecord> inserted = new CopyOnWriteArrayList<>();

    RunRecord byId(String runId) {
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

    @SuppressWarnings("unused")
    List<RunRecord> inserted() {
      return List.copyOf(inserted);
    }
  }
}

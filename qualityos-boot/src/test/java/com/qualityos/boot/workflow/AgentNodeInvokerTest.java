package com.qualityos.boot.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStopReason;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.SessionStore;
import com.qualityos.workflow.WorkflowAgentCall;
import com.qualityos.workflow.WorkflowAgentOutcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** D1 / D2 / D5：工作流子运行安装 RunContext、回填真实用量并隔离项目作用域。 */
class AgentNodeInvokerTest {

  private static final String GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"ok\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";

  @Test
  @DisplayName("Q03 线索：AGENT_NODE 声明的 outputSchema 必须进入子运行的 RunContext")
  void agentNodeSchemaReachesChildRunContext() {
    MapStore store = new MapStore();
    try (RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(16),
            Clock.systemUTC(),
            Duration.ofSeconds(30),
            new SensitiveDataSanitizer(List.of()),
            false)) {
      AtomicReference<String> observedSchema = new AtomicReference<>();
      ReActLoop loop = mock(ReActLoop.class);
      when(loop.runWithReason(any(), any(), any()))
          .thenAnswer(
              invocation -> {
                RunContext context = RunContext.current();
                observedSchema.set(
                    context.outputSchema() == null ? null : context.outputSchema().name());
                return new ReActLoop.ReActOutcome.Finished(GATE, RunStopReason.NATURAL);
              });
      ProfileRegistry registry = new ProfileRegistry();
      registry.register(profile("qa-gate"));
      AgentService agents = new AgentService(registry, loop, mock(SessionStore.class), coordinator);
      AgentNodeInvoker invoker = new AgentNodeInvoker(agents, coordinator);
      WorkflowAgentCall call =
          new WorkflowAgentCall(
              "wfr-q03",
              "gate",
              "qa-gate",
              "qa.quality_gate.v1",
              "prompt",
              "trc-q03",
              "order",
              "fat",
              () -> false,
              id -> {});

      WorkflowAgentOutcome outcome = invoker.invoke(call);

      assertThat(outcome.success()).isTrue();
      // 068 的终态校验走 PromptBuilder.effectiveOutputSchema -> RunContext.outputSchema；
      // 子运行拿不到 Schema 时，AGENT_NODE 的 outputSchema 只在内核侧事后兜底，子运行自身零纠偏、零结构约束。
      assertThat(observedSchema.get()).isEqualTo("qa.quality_gate.v1");
    }
  }

  @Test
  @DisplayName("D1/D2/D5 子运行在 RunContext 与调用项目作用域内执行，终态 COMPLETED 且用量回填")
  void childRunHasContextScopeAndUsage() {
    MapStore store = new MapStore();
    RunEventBus bus = new RunEventBus(16);
    try (RunCoordinator coordinator =
        new RunCoordinator(
            store,
            bus,
            Clock.systemUTC(),
            Duration.ofSeconds(30),
            new SensitiveDataSanitizer(List.of()),
            false)) {
      AtomicReference<String> observedRunId = new AtomicReference<>();
      AtomicReference<String> observedProject = new AtomicReference<>();
      AtomicReference<String> observedSchema = new AtomicReference<>();
      AtomicReference<Boolean> observedToken = new AtomicReference<>();
      ReActLoop loop = mock(ReActLoop.class);
      when(loop.runWithReason(any(), any(), any()))
          .thenAnswer(
              invocation -> {
                RunContext context = RunContext.current();
                observedRunId.set(context.runId());
                observedProject.set(ProjectContextHolder.current().projectId());
                observedSchema.set(
                    context.outputSchema() == null ? null : context.outputSchema().name());
                observedToken.set(context.cancellationToken() != null);
                return new ReActLoop.ReActOutcome.Finished(GATE, RunStopReason.NATURAL);
              });
      ProfileRegistry registry = new ProfileRegistry();
      registry.register(profile("qa-gate"));
      SessionStore sessions = mock(SessionStore.class);
      AgentService agents = new AgentService(registry, loop, sessions, coordinator);
      RunAuditReader auditReader = mock(RunAuditReader.class);
      when(auditReader.readByRunId(any()))
          .thenAnswer(
              invocation ->
                  new RunAuditReader.RunAuditSnapshot(
                      invocation.getArgument(0),
                      List.of(call(1L, 120, 30, 150, 12), call(2L, 80, 20, 100, 8)),
                      List.of()));
      AgentNodeInvoker invoker = new AgentNodeInvoker(agents, coordinator, auditReader);
      WorkflowAgentCall call =
          new WorkflowAgentCall(
              "wfr-1",
              "gate",
              "qa-gate",
              "qa.quality_gate.v1",
              "prompt",
              "trc-1",
              "payment",
              "prod",
              () -> false,
              id -> {});

      try (ProjectContextHolder.Scope outer =
          ProjectContextHolder.open(new ProjectContext("order", "fat"))) {
        WorkflowAgentOutcome outcome = invoker.invoke(call);

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.outputJson()).isEqualTo(GATE);
        assertThat(outcome.childRunId()).isNotBlank();
        assertThat(outcome.promptTokens()).isEqualTo(200);
        assertThat(outcome.completionTokens()).isEqualTo(50);
        assertThat(outcome.cacheReadTokens()).isEqualTo(20);
        assertThat(observedRunId.get()).isEqualTo(outcome.childRunId());
        assertThat(observedProject.get()).isEqualTo("payment");
        assertThat(observedSchema.get()).isEqualTo("qa.quality_gate.v1");
        assertThat(observedToken.get()).isTrue();
        RunRecord record = coordinator.find(outcome.childRunId()).orElseThrow();
        assertThat(record.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(record.projectId()).isEqualTo("payment");
        assertThat(record.env()).isEqualTo("prod");
        assertThat(ProjectContextHolder.current().projectId()).isEqualTo("order");
        assertThat(ProjectContextHolder.current().env()).isEqualTo("fat");
      }
    }
  }

  @Test
  @DisplayName("D1 子运行取消经 RunContext 令牌生效，返回 cancelled 且终态 CANCELLED")
  void childRunCancellationPropagatesThroughContextToken() {
    MapStore store = new MapStore();
    try (RunCoordinator coordinator =
        new RunCoordinator(
            store,
            new RunEventBus(16),
            Clock.systemUTC(),
            Duration.ofSeconds(30),
            new SensitiveDataSanitizer(List.of()),
            false)) {
      ReActLoop loop = mock(ReActLoop.class);
      when(loop.runWithReason(any(), any(), any()))
          .thenAnswer(
              invocation -> {
                RunContext context = RunContext.current();
                coordinator.cancel(context.runId());
                return new ReActLoop.ReActOutcome.Finished("", RunStopReason.NATURAL);
              });
      ProfileRegistry registry = new ProfileRegistry();
      registry.register(profile("qa-gate"));
      AgentService agents = new AgentService(registry, loop, mock(SessionStore.class), coordinator);
      AgentNodeInvoker invoker = new AgentNodeInvoker(agents, coordinator);
      WorkflowAgentCall call =
          new WorkflowAgentCall(
              "wfr-2",
              "gate",
              "qa-gate",
              "qa.quality_gate.v1",
              "prompt",
              "trc-2",
              "order",
              "fat",
              () -> false,
              id -> {});

      WorkflowAgentOutcome outcome = invoker.invoke(call);

      assertThat(outcome.cancelled()).isTrue();
      assertThat(outcome.success()).isFalse();
      assertThat(coordinator.find(outcome.childRunId()).orElseThrow().status())
          .isEqualTo(RunStatus.CANCELLED);
    }
  }

  private static RunAuditReader.LlmCallAuditRecord call(
      long id, int prompt, int completion, int total, int cacheRead) {
    return new RunAuditReader.LlmCallAuditRecord(
        id,
        "wfc-session",
        "wfc-run",
        true,
        1,
        "deepseek",
        "deepseek-chat",
        new Usage(prompt, completion, total, cacheRead, 0),
        "trc",
        true,
        null,
        5L,
        Instant.parse("2026-12-30T00:00:00Z"));
  }

  private static Profile profile(String name) {
    return new Profile(
        name,
        "测试",
        null,
        new Profile.ProviderRef("deepseek", "deepseek-chat", null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(null, null));
  }

  private static final class MapStore implements RunStore {

    private final Map<String, RunRecord> rows = new HashMap<>();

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
      RunRecord current = rows.get(runId);
      if (current == null || current.status() != RunStatus.ACCEPTED) {
        return false;
      }
      rows.put(runId, copy(current, RunStatus.RUNNING, null, null, false, startedAt));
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
          copy(
              current,
              terminalStatus,
              terminalReason,
              errorMessage,
              partialOutputIncomplete,
              finishedAt));
      return true;
    }

    @Override
    public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
      RunRecord current = rows.get(runId);
      if (current != null && !current.status().isTerminal()) {
        rows.put(
            runId,
            copy(
                current,
                current.status(),
                current.terminalReason(),
                current.errorMessage(),
                partialOutputIncomplete,
                current.finishedAt()));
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
        String error,
        boolean partial,
        Instant instant) {
      Instant started = status == RunStatus.RUNNING ? instant : current.startedAt();
      Instant finished = status.isTerminal() ? instant : null;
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
          partial,
          current.lastSeq(),
          current.acceptedAt(),
          started,
          current.deadlineAt(),
          finished,
          current.updatedAt());
    }
  }
}

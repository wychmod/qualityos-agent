package com.qualityos.boot.eval;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.agent.ToolExecutionContext;
import com.qualityos.core.eval.EvalCaseExecutor;
import com.qualityos.core.eval.EvalRuns;
import com.qualityos.core.filechange.TaskWorkspaceContext;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStopReason;
import com.qualityos.core.run.RuntimeContextSnapshot;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.session.Session;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 在评测运行里重放 Agent 或工作流。缺 Bean 时到执行期才失败。
 *
 * <p><b>每道题必须自己受理一次运行</b>：引擎已打开 {@link RunMode#EVAL} 的 {@code RunContext}，{@link
 * AgentService#process} 看到运行上下文就会走「已受理」分支，向 {@link RunCoordinator} 索要本次运行的句柄。少这一步会让 {@code
 * markRunning} 抛「运行不存在」，每道题都被记成失败（分数恒 0、门禁永远 {@code GATE_FAILED}），{@code runs} 表也没有评测子运行行——
 * 确定性评分本就要按 {@code childRunId} 读审计，缺行等于零证据。059 的 {@code DefaultEvalRunner} 同样先受理再调 {@code
 * process}，这里与它同口径。
 */
final class SpringEvalCaseExecutor implements EvalCaseExecutor {

  private static final String WORKFLOW = "WORKFLOW";

  private static final String CHANNEL = EvalRuns.CHANNEL;

  private static final String USER_ID = "eval";

  private static final int MIN_TIMEOUT_SECONDS = 1;

  private final ObjectProvider<AgentService> agents;

  private final ObjectProvider<WorkflowEngine> workflows;

  private final ObjectProvider<RunCoordinator> coordinators;

  /**
   * 单题时限（秒）。
   *
   * <p>不能沿用协调器的 60 秒默认值：Q05 已取消同步时代的硬上限，评测题（尤其是带工具的多轮重放）跑得更久会被写成 {@code TIMED_OUT}。这里取 {@code
   * qualityos.run.max-async-timeout-seconds}（默认 1800），与部署里其它长任务同一个封顶。
   */
  private final int caseTimeoutSeconds;

  SpringEvalCaseExecutor(
      ObjectProvider<AgentService> agents,
      ObjectProvider<WorkflowEngine> workflows,
      ObjectProvider<RunCoordinator> coordinators,
      int caseTimeoutSeconds) {
    this.agents = agents;
    this.workflows = workflows;
    this.coordinators = coordinators;
    this.caseTimeoutSeconds =
        caseTimeoutSeconds < MIN_TIMEOUT_SECONDS ? MIN_TIMEOUT_SECONDS : caseTimeoutSeconds;
  }

  @Override
  public EvalCaseExecution execute(EvalCaseExecutionRequest request) {
    long started = System.nanoTime();
    Replay replay = replay(request);
    long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    return new EvalCaseExecution(
        request.childRunId(), replay.output(), duration, replay.auditRunIds());
  }

  private Replay replay(EvalCaseExecutionRequest request) {
    if (WORKFLOW.equals(request.targetType())) {
      return replayWorkflow(request);
    }
    return new Replay(replayAgent(request), List.of());
  }

  private String replayAgent(EvalCaseExecutionRequest request) {
    AgentService agent = agents.getIfAvailable();
    if (agent == null) {
      throw new IllegalStateException("Agent 未装配");
    }
    RunCoordinator coordinator = coordinators.getIfAvailable();
    Session session = new Session(request.childRunId(), request.targetName(), CHANNEL, USER_ID);
    if (coordinator == null) {
      // 轻量装配（只跑执行端口、没有 018 协调器）：没有运行可受理，直接透传既有行为。
      String text = agent.process(session, request.evalCase().prompt());
      return text == null ? "" : text;
    }
    String runId = accept(coordinator, request, session);
    return invoke(coordinator, runId, agent, session, request.evalCase().prompt());
  }

  /** 受理这次题目的运行。外层评测运行只用于标记「本批评测」，每题仍是独立运行：确定性评分按 {@code childRunId} 读审计， 工具授权、终态与重启对账也都要按题隔离。 */
  private String accept(
      RunCoordinator coordinator, EvalCaseExecutionRequest request, Session session) {
    String runId =
        coordinator.accept(
            new RunCoordinator.Request(
                session.id(),
                session.profileName(),
                EvalRuns.ENTRY_POINT,
                RunMode.EVAL,
                null,
                null,
                Duration.ofSeconds(caseTimeoutSeconds),
                null),
            request.childRunId());
    coordinator.publishAccepted(runId);
    return runId;
  }

  private static String invoke(
      RunCoordinator coordinator,
      String runId,
      AgentService agent,
      Session session,
      String prompt) {
    // 运行上下文换成这次题目自己的：外层评测运行的 runId 留在快照里会让 AgentService 把
    // markRunning / 终态写到外层运行上，第一个节点收尾后后续题目全部报「运行不存在」。
    RuntimeContextSnapshot runtime =
        new RuntimeContextSnapshot(
            TraceContext.snapshot(),
            ProfileContext.current(),
            ToolExecutionContext.agentName(),
            PrincipalContext.currentOrNull(),
            coordinator.context(runId),
            TaskWorkspaceContext.current(),
            ProjectContextHolder.currentOrNull());
    String reply;
    try (RuntimeContextSnapshot.Scope ignored = runtime.openInCurrentThread()) {
      reply = agent.process(session, prompt);
    } catch (RuntimeException failure) {
      coordinator.fail(runId, failure);
      throw failure;
    }
    boolean terminal =
        coordinator.find(runId).map(RunRecord::status).map(RunStatus::isTerminal).orElse(false);
    if (!terminal) {
      // 没有交互挂起就是自然收尾：与 059 同口径，避免运行停在 RUNNING 等看门狗收成 TIMED_OUT。
      coordinator.complete(runId, RunStopReason.NATURAL);
    }
    return reply == null ? "" : reply;
  }

  /**
   * 工作流目标的审计落在各 Agent 节点子运行上（{@code WorkflowNodeExecution.childRunId}）。把这些 runId 一并返回， 评分才能读到 token
   * 与工具轨迹；只按评测自己的 {@code childRunId} 查会得到空轨迹。
   */
  private Replay replayWorkflow(EvalCaseExecutionRequest request) {
    WorkflowEngine engine = workflows.getIfAvailable();
    if (engine == null) {
      throw new IllegalStateException("工作流引擎未装配");
    }
    String vars = request.evalCase().contextJson();
    WorkflowRunDetail detail =
        engine.start(
            new WorkflowStartRequest(
                request.projectId(),
                request.env(),
                request.targetName(),
                vars == null || vars.isBlank() ? "{}" : vars,
                null,
                null,
                null,
                false,
                request.evalRunId()));
    if (detail == null || detail.run() == null || detail.run().outputJson() == null) {
      return new Replay("", nodeRunIds(detail));
    }
    return new Replay(detail.run().outputJson(), nodeRunIds(detail));
  }

  private static List<String> nodeRunIds(WorkflowRunDetail detail) {
    if (detail == null || detail.nodeExecutions() == null) {
      return List.of();
    }
    List<String> ids = new java.util.ArrayList<>(detail.nodeExecutions().size());
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      String childRunId = execution == null ? null : execution.childRunId();
      if (childRunId != null && !childRunId.isBlank() && !ids.contains(childRunId)) {
        ids.add(childRunId);
      }
    }
    return List.copyOf(ids);
  }

  /** 一次重放：工作流输出加上承载其审计的运行标识。 */
  private record Replay(String output, List<String> auditRunIds) {

    Replay {
      auditRunIds = auditRunIds == null ? List.of() : List.copyOf(auditRunIds);
    }
  }
}

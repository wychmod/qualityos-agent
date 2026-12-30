package com.qualityos.boot.workflow;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.agent.ToolExecutionContext;
import com.qualityos.core.filechange.TaskWorkspaceContext;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStopReason;
import com.qualityos.core.run.RuntimeContextSnapshot;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.session.Session;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.workflow.WorkflowAgentCall;
import com.qualityos.workflow.WorkflowAgentInvoker;
import com.qualityos.workflow.WorkflowAgentOutcome;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** 把工作流 Agent 节点接到既有运行协调器和 {@link AgentService}。令牌由引擎侧记 0。 */
@Component
@ConditionalOnBean({AgentService.class, RunCoordinator.class})
public final class AgentNodeInvoker implements WorkflowAgentInvoker {

  private static final Logger LOG = LoggerFactory.getLogger(AgentNodeInvoker.class);

  /** 工作流节点子运行的入口名。 */
  private static final String WORKFLOW_ENTRY_POINT = "workflow";

  private final AgentService agents;
  private final RunCoordinator runs;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：AgentService 与 RunCoordinator 是注入的共享协作者，本类不返回它们。" + "撤销条件：新增暴露这些字段的 getter。")
  public AgentNodeInvoker(AgentService agents, RunCoordinator runs) {
    this.agents = agents;
    this.runs = runs;
  }

  @Override
  public WorkflowAgentOutcome invoke(WorkflowAgentCall call) {
    String childId = "wfc" + UUID.randomUUID().toString().replace("-", "");
    call.bindChildRun().accept(childId);
    if (call.cancelled() != null && call.cancelled().getAsBoolean()) {
      return new WorkflowAgentOutcome(false, true, null, "cancelled", childId, 0, 0, 0);
    }
    try {
      String runId = runs.accept(request(call, childId), childId);
      runs.publishAccepted(runId);
      String text = invoke(runId, call, childId);
      if (text == null || text.isBlank()) {
        return new WorkflowAgentOutcome(false, false, null, "Agent 没有返回文本", childId, 0, 0, 0);
      }
      return new WorkflowAgentOutcome(true, false, text, null, childId, 0, 0, 0);
    } catch (RuntimeException failure) {
      LOG.debug("workflow child run failed: {}", safe(failure.getMessage()));
      return new WorkflowAgentOutcome(
          false, false, null, safe(failure.getMessage()), childId, 0, 0, 0);
    }
  }

  /**
   * 在自己的运行上下文里跑节点。
   *
   * <p>不装这次子运行的上下文时，{@code AgentService} 会沿用调用方线程上的外层运行（工作流节点由评测/试跑触发时就是 那一批的
   * runId）：节点收尾会把外层运行置成终态，后续节点全部报「运行不存在」，且评测与试跑的隔离（记忆提取、外发 Hook） 在该节点内失效——子运行行标的是外层模式，不是本次调用的模式。
   */
  private String invoke(String runId, WorkflowAgentCall call, String childId) {
    RunContext context = runs.context(runId);
    RuntimeContextSnapshot runtime =
        new RuntimeContextSnapshot(
            TraceContext.snapshot(),
            ProfileContext.current(),
            ToolExecutionContext.agentName(),
            PrincipalContext.currentOrNull(),
            context,
            TaskWorkspaceContext.current(),
            ProjectContextHolder.currentOrNull());
    String text;
    try (RuntimeContextSnapshot.Scope ignored = runtime.openInCurrentThread()) {
      text =
          agents.process(
              new Session(childId, call.agentName(), "workflow", userId()), call.prompt());
    } catch (RuntimeException failure) {
      runs.fail(runId, failure);
      throw failure;
    }
    boolean terminal =
        runs.find(runId).map(RunRecord::status).map(RunStatus::isTerminal).orElse(false);
    if (!terminal) {
      runs.complete(runId, RunStopReason.NATURAL);
    }
    return text;
  }

  /**
   * 受理这次节点调用。
   *
   * <p>模式跟随调用方线程上的运行：评测批跑（{@code RunMode.EVAL}）与试跑（{@code PREFLIGHT}）里的 Agent 节点必须继承 同一套隔离语义，不能退回
   * {@code NORMAL}。
   *
   * <p>截止时间取调用方运行的剩余预算，而不是新建一个 60 秒默认窗口：Q05 已明确取消同步时代的 60 秒上限，工作流节点的时长由 工作流自己的 {@code
   * maxTimeoutSeconds} 约束；这里另起默认窗口会把长节点的收尾写成 {@code TIMED_OUT}。调用方没有运行上下文时 退回既有默认值（60 秒）。
   */
  private RunCoordinator.Request request(WorkflowAgentCall call, String childId) {
    RunContext caller = RunContext.current();
    RunMode mode = caller == null || caller.mode() == null ? RunMode.NORMAL : caller.mode();
    return new RunCoordinator.Request(
        childId,
        call.agentName(),
        WORKFLOW_ENTRY_POINT,
        mode,
        userId(),
        call.traceId(),
        remainingBudget(caller),
        call.workflowRunId());
  }

  /** 调用方运行的剩余预算；无调用方运行或未设截止时间时返回 null，由协调器套默认值。 */
  private Duration remainingBudget(RunContext caller) {
    RunMode mode = caller == null ? null : caller.mode();
    if (caller == null || caller.deadlineAt() == null || mode != RunMode.EVAL) {
      return null;
    }
    Duration left = Duration.between(runs.clock().instant(), caller.deadlineAt());
    return left.isNegative() || left.isZero() ? Duration.ofSeconds(1) : left;
  }

  private static String userId() {
    Principal principal = PrincipalContext.currentOrNull();
    if (principal == null || principal.id() == null || principal.id().isBlank()) {
      return "workflow";
    }
    return principal.id();
  }

  private static String safe(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }
}

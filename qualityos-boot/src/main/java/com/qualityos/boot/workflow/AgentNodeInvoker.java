package com.qualityos.boot.workflow;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.session.Session;
import com.qualityos.workflow.WorkflowAgentCall;
import com.qualityos.workflow.WorkflowAgentInvoker;
import com.qualityos.workflow.WorkflowAgentOutcome;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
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

  private static final String ENTRY_POINT = "workflow";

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
    RunMode mode = call.mode() == null ? RunMode.NORMAL : call.mode();
    ProjectContext project = ProjectContext.ofOrDefault(call.projectId(), call.env());
    try (ProjectContextHolder.Scope ignored = ProjectContextHolder.open(project)) {
      try {
        runs.accept(request(call, childId, mode), childId);
        runs.publishAccepted(childId);
      } catch (RuntimeException failure) {
        LOG.debug("workflow child accept failed: {}", safe(failure.getMessage()));
        return new WorkflowAgentOutcome(
            false, false, null, safe(failure.getMessage()), childId, 0, 0, 0);
      }
      RunContext context = runs.context(childId);
      String text;
      try (RunContext.Scope runScope = RunContext.open(context)) {
        text =
            agents.process(
                new Session(childId, call.agentName(), "workflow", userId()), call.prompt());
      } catch (RuntimeException failure) {
        failIfActive(childId, failure);
        LOG.debug("workflow child failed: {}", safe(failure.getMessage()));
        return new WorkflowAgentOutcome(
            false, false, null, safe(failure.getMessage()), childId, 0, 0, 0);
      }
      completeIfActive(childId);
      if (text == null || text.isBlank()) {
        return new WorkflowAgentOutcome(false, false, null, "Agent 没有返回文本", childId, 0, 0, 0);
      }
      return new WorkflowAgentOutcome(true, false, text, null, childId, 0, 0, 0);
    }
  }

  private void completeIfActive(String childId) {
    RunRecord record = runs.find(childId).orElse(null);
    if (record == null || !record.status().isTerminal()) {
      runs.complete(childId);
    }
  }

  private void failIfActive(String childId, RuntimeException failure) {
    try {
      RunRecord record = runs.find(childId).orElse(null);
      if (record != null && !record.status().isTerminal()) {
        runs.fail(childId, failure);
      }
    } catch (RuntimeException ignored) {
      // 终态收敛失败不覆盖节点错误。
    }
  }

  private static RunCoordinator.Request request(
      WorkflowAgentCall call, String childId, RunMode mode) {
    return new RunCoordinator.Request(
        childId,
        call.agentName(),
        ENTRY_POINT,
        mode,
        userId(),
        call.traceId(),
        null,
        call.workflowRunId());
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

package com.qualityos.boot.eval;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.eval.EvalCaseExecutor;
import com.qualityos.core.eval.EvalRuns;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.session.Session;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;

/** 在已经打开的 EVAL 运行里重放 Agent 或工作流。缺 Bean 时到执行期才失败。 */
final class SpringEvalCaseExecutor implements EvalCaseExecutor {

  private static final String WORKFLOW = "WORKFLOW";

  private final ObjectProvider<AgentService> agents;

  private final ObjectProvider<WorkflowEngine> workflows;

  SpringEvalCaseExecutor(
      ObjectProvider<AgentService> agents, ObjectProvider<WorkflowEngine> workflows) {
    this.agents = agents;
    this.workflows = workflows;
  }

  @Override
  public EvalCaseExecution execute(EvalCaseExecutionRequest request) {
    long started = System.nanoTime();
    String output = replay(request);
    long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    return new EvalCaseExecution(request.childRunId(), output, duration);
  }

  private String replay(EvalCaseExecutionRequest request) {
    if (WORKFLOW.equals(request.targetType())) {
      return replayWorkflow(request);
    }
    return replayAgent(request);
  }

  private String replayAgent(EvalCaseExecutionRequest request) {
    AgentService agent = agents.getIfAvailable();
    if (agent == null) {
      throw new IllegalStateException("Agent 未装配");
    }
    Session session =
        new Session(request.childRunId(), request.targetName(), EvalRuns.CHANNEL, "eval");
    String text = agent.process(session, request.evalCase().prompt());
    return text == null ? "" : text;
  }

  private String replayWorkflow(EvalCaseExecutionRequest request) {
    WorkflowEngine engine = workflows.getIfAvailable();
    if (engine == null) {
      throw new IllegalStateException("工作流引擎未装配");
    }
    String vars = request.evalCase().contextJson();
    ProjectContext scope = ProjectContext.ofOrDefault(request.projectId(), request.env());
    WorkflowRunDetail detail =
        engine.start(
            new WorkflowStartRequest(
                scope.projectId(),
                scope.env(),
                request.targetName(),
                vars == null || vars.isBlank() ? "{}" : vars,
                null,
                null,
                null,
                false,
                request.evalRunId(),
                RunMode.EVAL));
    if (detail == null || detail.run() == null || detail.run().outputJson() == null) {
      return "";
    }
    return detail.run().outputJson();
  }
}

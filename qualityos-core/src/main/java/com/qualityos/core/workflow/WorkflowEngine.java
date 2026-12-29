package com.qualityos.core.workflow;

import java.util.List;

/** 工作流注册与执行端口。实现在 {@code qualityos-workflow}，core 不依赖它。 */
public interface WorkflowEngine {

  /** 校验后保存。{@code checkAgentExists} 为真时未知 Agent 直接 400，且不写库。 */
  WorkflowDefinition register(String projectId, String document, boolean checkAgentExists);

  List<WorkflowDefinition> listDefinitions(String projectId);

  WorkflowRunDetail start(WorkflowStartRequest request);

  WorkflowRunDetail getRun(String workflowRunId);

  List<WorkflowRun> listRuns(
      String projectId, String env, String status, String workflowName, int limit);

  WorkflowRunDetail cancel(String workflowRunId);

  WorkflowRunDetail resume(String workflowRunId);
}

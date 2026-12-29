package com.qualityos.core.workflow;

import java.util.List;

/** 一次运行加上按开始时间排列的节点轨迹。 */
public record WorkflowRunDetail(WorkflowRun run, List<WorkflowNodeExecution> nodeExecutions) {

  public WorkflowRunDetail {
    nodeExecutions = nodeExecutions == null ? List.of() : List.copyOf(nodeExecutions);
  }
}

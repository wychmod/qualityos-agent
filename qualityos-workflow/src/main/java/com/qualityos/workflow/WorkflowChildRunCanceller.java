package com.qualityos.workflow;

/** 取消 Agent 节点已经绑定的子运行。生产实现转到 {@code RunCoordinator.cancel}。 */
public interface WorkflowChildRunCanceller {

  void cancel(String childRunId);
}

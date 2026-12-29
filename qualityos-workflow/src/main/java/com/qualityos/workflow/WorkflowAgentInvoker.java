package com.qualityos.workflow;

/** 工作流里的 Agent 节点。测试注入脚本实现，生产实现在 boot。 */
public interface WorkflowAgentInvoker {

  WorkflowAgentOutcome invoke(WorkflowAgentCall call);
}

package com.qualityos.core.workflow;

/** 工作流节点种类（PRD-Q07）。 */
public enum WorkflowNodeType {
  AGENT_NODE,
  DETERMINISTIC_TOOL_NODE,
  CONDITION_GATE_NODE,
  PARALLEL_BRANCH_NODE
}

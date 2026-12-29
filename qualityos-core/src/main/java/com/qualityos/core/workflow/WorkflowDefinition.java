package com.qualityos.core.workflow;

import java.time.Instant;
import java.util.List;

/** 一份版本化的工作流定义。图结构随 YAML 一起保存，执行时不再二次猜测。 */
public record WorkflowDefinition(
    String id,
    String projectId,
    String name,
    int version,
    String definitionYaml,
    boolean builtin,
    String entryNode,
    WorkflowBudget budget,
    List<WorkflowNodeSpec> nodes,
    List<WorkflowEdgeSpec> edges,
    List<RetryLoopEdgeSpec> retryEdges,
    Instant createdAt,
    Instant updatedAt) {

  public WorkflowDefinition {
    budget = budget == null ? WorkflowBudget.unlimited() : budget;
    nodes = nodes == null ? List.of() : List.copyOf(nodes);
    edges = edges == null ? List.of() : List.copyOf(edges);
    retryEdges = retryEdges == null ? List.of() : List.copyOf(retryEdges);
  }

  /** 按节点标识查找；没有则返回 null。 */
  public WorkflowNodeSpec node(String nodeId) {
    if (nodeId == null) {
      return null;
    }
    for (WorkflowNodeSpec node : nodes) {
      if (nodeId.equals(node.id())) {
        return node;
      }
    }
    return null;
  }
}

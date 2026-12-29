package com.qualityos.core.workflow;

import java.util.List;

/**
 * 一个节点的声明。
 *
 * <p>{@code toolArgsJson} 是对象 JSON。条件分支与并行分支只在对应节点类型上有值。
 */
public record WorkflowNodeSpec(
    String id,
    WorkflowNodeType type,
    String toolName,
    String toolArgsJson,
    boolean captureFailureAsOutput,
    String agentName,
    String outputSchema,
    String promptTemplate,
    List<Case> cases,
    String defaultTarget,
    List<String> branches,
    int maxParallelBranches) {

  /** 条件门的一条分支。 */
  public record Case(String when, String target) {}

  public WorkflowNodeSpec {
    cases = cases == null ? List.of() : List.copyOf(cases);
    branches = branches == null ? List.of() : List.copyOf(branches);
  }
}

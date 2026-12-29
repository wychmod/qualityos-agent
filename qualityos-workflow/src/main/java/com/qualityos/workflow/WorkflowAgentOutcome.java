package com.qualityos.workflow;

/** Agent 节点的一次结果。确定性节点不走这里。 */
public record WorkflowAgentOutcome(
    boolean success,
    boolean cancelled,
    String outputJson,
    String errorMessage,
    String childRunId,
    int promptTokens,
    int completionTokens,
    int cacheReadTokens) {}

package com.qualityos.core.workflow;

import java.time.Instant;

/** 一个节点的一次尝试。确定性节点的三路令牌必须保持 0。 */
public record WorkflowNodeExecution(
    String executionId,
    String workflowRunId,
    String nodeId,
    WorkflowNodeType nodeType,
    int attempt,
    WorkflowNodeStatus status,
    String childRunId,
    String inputJson,
    String outputJson,
    String errorMessage,
    int promptTokens,
    int completionTokens,
    int cacheReadTokens,
    long durationMs,
    Instant startedAt,
    Instant finishedAt) {

  /** 该节点消耗的模型调用量。确定性节点与条件门为 0。 */
  public int llmCalls() {
    int calls = promptTokens + completionTokens;
    return calls + cacheReadTokens;
  }
}

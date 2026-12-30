package com.qualityos.core.workflow;

import com.qualityos.core.run.RunMode;

/** 启动一次工作流。{@code varsJson} 可以包含 {@code agentOverrides}。 */
public record WorkflowStartRequest(
    String projectId,
    String env,
    String workflowName,
    String varsJson,
    Integer maxTotalTokens,
    Integer maxTimeoutSeconds,
    String callbackUrl,
    boolean async,
    String traceId,
    RunMode mode) {

  public WorkflowStartRequest {
    mode = mode == null ? RunMode.NORMAL : mode;
  }

  /** 既有 9 参兼容构造：默认 {@link RunMode#NORMAL}。 */
  public WorkflowStartRequest(
      String projectId,
      String env,
      String workflowName,
      String varsJson,
      Integer maxTotalTokens,
      Integer maxTimeoutSeconds,
      String callbackUrl,
      boolean async,
      String traceId) {
    this(
        projectId,
        env,
        workflowName,
        varsJson,
        maxTotalTokens,
        maxTimeoutSeconds,
        callbackUrl,
        async,
        traceId,
        RunMode.NORMAL);
  }
}

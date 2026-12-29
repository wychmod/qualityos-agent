package com.qualityos.core.workflow;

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
    String traceId) {}

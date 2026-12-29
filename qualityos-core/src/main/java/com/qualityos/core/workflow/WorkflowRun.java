package com.qualityos.core.workflow;

import java.time.Instant;

/**
 * 一次工作流运行。
 *
 * <p>{@code resumeCount} 不单独占列：它写在 {@code varsJson} 的保留字段里，由引擎读写。本记录上的值是已经拆出来的次数。
 */
public record WorkflowRun(
    String workflowRunId,
    String workflowName,
    int workflowVersion,
    String projectId,
    String env,
    String traceId,
    WorkflowStatus status,
    String stopReason,
    String varsJson,
    String outputJson,
    String callbackUrl,
    Integer maxTotalTokens,
    Integer maxTimeoutSeconds,
    int promptTokens,
    int completionTokens,
    int cacheReadTokens,
    int resumeCount,
    Instant startedAt,
    Instant finishedAt) {

  /** 三路令牌合计，供预算闸门使用。 */
  public int totalTokens() {
    return promptTokens + completionTokens + cacheReadTokens;
  }
}

package com.qualityos.core.eval;

/** 启动一次持久化评测。{@code targetType} 取 {@code AGENT} 或 {@code WORKFLOW}。 */
public record EvalStartRequest(
    String projectId,
    String env,
    String datasetId,
    String targetType,
    String targetName,
    String baselineEvalRunId,
    String judgeProfile,
    Integer maxTotalTokens) {}

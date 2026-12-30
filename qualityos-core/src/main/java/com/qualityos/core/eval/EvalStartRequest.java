package com.qualityos.core.eval;

/**
 * 启动一次持久化评测。{@code targetType} 取 {@code AGENT} 或 {@code WORKFLOW}。
 *
 * <p>{@code judgeProfile} 为预留字段：当前未装配按 Profile 选择裁判模型的客户端时忽略该值，裁判结果记 {@code
 * SKIPPED}；生产裁判接入后再按该字段路由。
 */
public record EvalStartRequest(
    String projectId,
    String env,
    String datasetId,
    String targetType,
    String targetName,
    String baselineEvalRunId,
    String judgeProfile,
    Integer maxTotalTokens) {}

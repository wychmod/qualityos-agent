package com.qualityos.core.workflow;

/**
 * 显式有界重试边。
 *
 * @param maxAttempts 必须在 1 到 5 之间
 * @param rollbackWorkspaceOnExhaust 次数用尽后是否按 025 逆序回退工作区
 */
public record RetryLoopEdgeSpec(
    String from,
    String to,
    String condition,
    int maxAttempts,
    boolean rollbackWorkspaceOnExhaust) {}

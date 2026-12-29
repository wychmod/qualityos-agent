package com.qualityos.web.api.dto;

/**
 * {@code POST /api/v1/runs/async} 的响应体（契约 §1）。
 *
 * @param runId 运行标识
 * @param status 当前状态（新受理恒为 {@code ACCEPTED}，幂等重放为库里此刻的状态）
 * @param projectId 作用域项目
 * @param env 作用域环境
 * @param replayed 是否为幂等重放（{@code true} 表示本次按 200 返回）
 */
public record AsyncRunAcceptedView(
    String runId, String status, String projectId, String env, boolean replayed) {}

package com.qualityos.core.run;

/**
 * 异步受理结果（契约 §1）。
 *
 * <p>三种成功语义靠 {@link #replayed()} 区分：新受理为 {@code 202}，同键同体的幂等重放为 {@code 200}。同键不同体不入本记录—— 那条路径直接抛
 * 409，不会产出结果。
 *
 * @param runId 运行标识
 * @param status 当前运行状态（新受理恒为 {@link RunStatus#ACCEPTED}，重放为库里此刻的状态）
 * @param projectId 作用域项目
 * @param env 作用域环境
 * @param replayed 是否为幂等重放（{@code true} → 200）
 */
public record AsyncRunSubmitResult(
    String runId, RunStatus status, String projectId, String env, boolean replayed) {}

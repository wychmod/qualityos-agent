package com.qualityos.web.api.dto;

/**
 * {@code POST /api/v1/runs/async} 的请求体（契约 §1）。
 *
 * <p>{@code outputSchema} 可空：Q03 的结构化输出是<b>软集成</b>——没有该字段时按自由文本跑，有则照 Q03 的强校验执行 （非法声明一律
 * 400，零运行行、零模型调用）。
 *
 * <p>{@code callbackHeaders} 只接受 {@code ^X-Callback-[A-Za-z0-9-]+$}（最多 8 项、值 ≤ 256 字符、零 CR/LF）， 由
 * {@code RunApiController} 在受理前逐项校验；非法一律 400，而不是静默丢弃——调用方需要知道自己的头没被接受。
 *
 * @param profile Agent 名
 * @param message 用户消息
 * @param timeoutSeconds 申请的异步超时（秒）；{@code null} 沿用默认
 * @param maxIterations 申请的轮数上限；{@code null} 沿用 Profile 默认
 * @param callbackUrl 终态回调地址；{@code null} 表示不回调
 * @param callbackHeaders 随回调发送的 {@code X-Callback-*} 头
 * @param externalRef 外部引用（MR / build / job 号）
 * @param outputSchema 结构化输出声明（soft 集成 Q03）
 * @param projectId 作用域项目（头体冲突 → 400）
 * @param env 作用域环境（头体冲突 → 400）
 */
public record AsyncRunRequestView(
    String profile,
    String message,
    Integer timeoutSeconds,
    Integer maxIterations,
    String callbackUrl,
    java.util.Map<String, String> callbackHeaders,
    String externalRef,
    OutputSchemaRequest outputSchema,
    String projectId,
    String env) {

  public AsyncRunRequestView {
    // 回调头是不可变快照：DTO 出自反序列化，之后任何对原 Map 的改动都不该影响已受理的请求。
    // JSON null 值在构造期显式拒绝（映射 400），而不是让 Map.copyOf 抛 NPE（500）。
    if (callbackHeaders == null) {
      callbackHeaders = java.util.Map.of();
    } else {
      for (java.util.Map.Entry<String, String> entry : callbackHeaders.entrySet()) {
        if (entry.getKey() == null || entry.getValue() == null) {
          throw new IllegalArgumentException("callbackHeaders 的值不能为空");
        }
      }
      callbackHeaders = java.util.Map.copyOf(callbackHeaders);
    }
  }
}

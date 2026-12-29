package com.qualityos.web.api.dto;

/**
 * 同步运行请求（068）：在既有流式入口之外提供一个「拿完整结果再返回」的入口，供 CI / QA 平台直接消费。
 *
 * <p>作用域字段与外层流式入口同口径：与请求头冲突返回 400，越权返回 403；{@code outputSchema} 非法同样 400 且零模型调用。
 *
 * @param profile 目标 Agent 名（必填）
 * @param message 用户消息（必填，≤ 32KB）
 * @param projectId 业务项目（与请求头冲突 400）
 * @param env 目标环境（与请求头冲突 400）
 * @param outputSchema 期望的结构化输出声明（可空）
 */
public record SyncRunRequest(
    String profile,
    String message,
    String projectId,
    String env,
    OutputSchemaRequest outputSchema) {

  /** 068 简化构造：未声明结构化输出。 */
  public SyncRunRequest(String profile, String message, String projectId, String env) {
    this(profile, message, projectId, env, null);
  }
}

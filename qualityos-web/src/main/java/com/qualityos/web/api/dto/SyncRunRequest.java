package com.qualityos.web.api.dto;

import java.util.List;

/**
 * 同步运行请求（068）：在既有流式入口之外提供一个「拿完整结果再返回」的入口，供 CI / QA 平台直接消费。
 *
 * <p>作用域字段与外层流式入口同口径：与请求头冲突返回 400，越权返回 403；{@code outputSchema} 非法同样 400 且零模型调用。
 *
 * <p>PRD-Q04：新增可选 {@code mediaIds}（本轮附图）。空表时与 068 行为逐字节一致。
 *
 * @param profile 目标 Agent 名（必填）
 * @param message 用户消息（必填，≤ 32KB；纯图消息允许空串）
 * @param projectId 业务项目（与请求头冲突 400）
 * @param env 目标环境（与请求头冲突 400）
 * @param outputSchema 期望的结构化输出声明（可空）
 * @param mediaIds 受管图片标识（可空）
 */
public record SyncRunRequest(
    String profile,
    String message,
    String projectId,
    String env,
    OutputSchemaRequest outputSchema,
    List<String> mediaIds) {

  public SyncRunRequest {
    mediaIds = mediaIds == null ? List.of() : List.copyOf(mediaIds);
  }

  /** 068 的 5 参兼容构造：未附带图片。 */
  public SyncRunRequest(
      String profile,
      String message,
      String projectId,
      String env,
      OutputSchemaRequest outputSchema) {
    this(profile, message, projectId, env, outputSchema, List.of());
  }

  /** 068 简化构造：未声明结构化输出。 */
  public SyncRunRequest(String profile, String message, String projectId, String env) {
    this(profile, message, projectId, env, null, List.of());
  }
}

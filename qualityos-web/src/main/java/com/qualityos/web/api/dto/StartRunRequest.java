package com.qualityos.web.api.dto;

/**
 * 发起一次运行。interactive 默认为 false；waitTimeoutSeconds 为空时用服务端默认值；projectId/env 与请求头冲突时返回 400。
 *
 * <p>068：新增可选 {@code outputSchema}。为空时行为与 056 逐字节一致（自由文本 + 既有流式事件集合）。
 *
 * @param content 用户消息
 * @param interactive 是否允许 022 交互
 * @param waitTimeoutSeconds 交互等待上限（秒）
 * @param projectId 业务项目（与请求头冲突 400）
 * @param env 目标环境（与请求头冲突 400）
 * @param outputSchema 期望的结构化输出声明（可空）
 */
public record StartRunRequest(
    String content,
    Boolean interactive,
    Integer waitTimeoutSeconds,
    String projectId,
    String env,
    OutputSchemaRequest outputSchema) {

  /** 068 前既有 5 参构造（PRD-Q02）：未声明结构化输出。 */
  public StartRunRequest(
      String content,
      Boolean interactive,
      Integer waitTimeoutSeconds,
      String projectId,
      String env) {
    this(content, interactive, waitTimeoutSeconds, projectId, env, null);
  }

  /** 022 既有 3 参构造兼容。 */
  public StartRunRequest(String content, Boolean interactive, Integer waitTimeoutSeconds) {
    this(content, interactive, waitTimeoutSeconds, null, null, null);
  }

  /** 既有调用兼容：非交互。 */
  public StartRunRequest(String content) {
    this(content, Boolean.FALSE, null, null, null, null);
  }
}

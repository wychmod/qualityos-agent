package com.qualityos.web.api.dto;

/** 发起一次运行。interactive 默认为 false；waitTimeoutSeconds 为空时用服务端默认值；projectId/env 与请求头冲突时返回 400。 */
public record StartRunRequest(
    String content, Boolean interactive, Integer waitTimeoutSeconds, String projectId, String env) {

  /** 022 既有 3 参构造兼容。 */
  public StartRunRequest(String content, Boolean interactive, Integer waitTimeoutSeconds) {
    this(content, interactive, waitTimeoutSeconds, null, null);
  }

  /** 既有调用兼容：非交互。 */
  public StartRunRequest(String content) {
    this(content, Boolean.FALSE, null, null, null);
  }
}

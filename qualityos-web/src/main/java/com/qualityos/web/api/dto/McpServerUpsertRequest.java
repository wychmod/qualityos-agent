package com.qualityos.web.api.dto;

import com.qualityos.core.project.ProjectContext;

/** MCP 服务新增 / 更新请求（028 + PRD-Q02 作用域字段）。 */
public record McpServerUpsertRequest(
    String name,
    String transport,
    Boolean enabled,
    String command,
    String url,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    Integer connectTimeoutMs,
    Integer readTimeoutMs,
    Boolean connectNow,
    String projectId,
    String env) {

  public McpServerUpsertRequest(
      String name,
      String transport,
      Boolean enabled,
      String command,
      String url,
      String credentialRef,
      String authHeaderName,
      String authScheme,
      Integer connectTimeoutMs,
      Integer readTimeoutMs,
      Boolean connectNow) {
    this(
        name,
        transport,
        enabled,
        command,
        url,
        credentialRef,
        authHeaderName,
        authScheme,
        connectTimeoutMs,
        readTimeoutMs,
        connectNow,
        ProjectContext.WILDCARD,
        ProjectContext.WILDCARD);
  }
}

package com.qualityos.web.api.dto;

import com.qualityos.core.mcp.McpServerDefinition;
import com.qualityos.core.project.ProjectContext;
import java.time.Instant;

/** MCP 服务配置视图（028 + PRD-Q02）：只暴露受控凭据引用、安全端点摘要与项目环境作用域，零明文密钥。 */
public record McpServerView(
    String name,
    String transport,
    boolean enabled,
    String command,
    String endpointSummary,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    int connectTimeoutMs,
    int readTimeoutMs,
    String source,
    String createdBy,
    Instant createdAt,
    Instant updatedAt,
    String projectId,
    String env) {

  public McpServerView(
      String name,
      String transport,
      boolean enabled,
      String command,
      String endpointSummary,
      String credentialRef,
      String authHeaderName,
      String authScheme,
      int connectTimeoutMs,
      int readTimeoutMs,
      String source,
      String createdBy,
      Instant createdAt,
      Instant updatedAt) {
    this(
        name,
        transport,
        enabled,
        command,
        endpointSummary,
        credentialRef,
        authHeaderName,
        authScheme,
        connectTimeoutMs,
        readTimeoutMs,
        source,
        createdBy,
        createdAt,
        updatedAt,
        ProjectContext.WILDCARD,
        ProjectContext.WILDCARD);
  }

  public static McpServerView from(McpServerDefinition definition) {
    return new McpServerView(
        definition.name(),
        definition.transport().name(),
        definition.enabled(),
        definition.command(),
        com.qualityos.tool.mcp.McpClientService.endpointSummary(definition),
        definition.credentialRef(),
        definition.authHeaderName(),
        definition.authScheme(),
        definition.connectTimeoutMs(),
        definition.readTimeoutMs(),
        definition.source().name(),
        definition.createdBy(),
        definition.createdAt(),
        definition.updatedAt(),
        definition.projectId(),
        definition.targetEnv());
  }
}

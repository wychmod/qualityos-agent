package com.qualityos.tool.mcp;

import com.qualityos.core.mcp.McpTransportType;
import com.qualityos.core.project.ProjectContext;
import java.util.Map;

/**
 * 一个 MCP server 的配置条目（{@code .qualityos/mcp_servers.yaml} 的一条）。
 *
 * <p>028 起扩展支持 {@code streamable_http}；PRD-Q02 起扩展支持 {@code projectId} / {@code targetEnv} 作用域字段（缺省
 * {@code *} / {@code *}，保持向后兼容）；并支持可选 {@code headers} 透传远端自定义请求头。
 */
public record McpServerConfig(
    String name,
    String transport,
    String command,
    Map<String, String> env,
    String url,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    boolean enabled,
    int connectTimeoutMs,
    int readTimeoutMs,
    String projectId,
    String targetEnv,
    Map<String, String> headers) {

  /** 旧 4 参构造：stdio + 默认超时 + 启用 + 全局共享作用域。 */
  public McpServerConfig(String name, String transport, String command, Map<String, String> env) {
    this(
        name,
        transport,
        command,
        env,
        null,
        null,
        "Authorization",
        "Bearer",
        true,
        10_000,
        30_000,
        ProjectContext.WILDCARD,
        ProjectContext.WILDCARD,
        Map.of());
  }

  /** 028 既有 11 参构造：默认全局共享作用域（* / *）。 */
  public McpServerConfig(
      String name,
      String transport,
      String command,
      Map<String, String> env,
      String url,
      String credentialRef,
      String authHeaderName,
      String authScheme,
      boolean enabled,
      int connectTimeoutMs,
      int readTimeoutMs) {
    this(
        name,
        transport,
        command,
        env,
        url,
        credentialRef,
        authHeaderName,
        authScheme,
        enabled,
        connectTimeoutMs,
        readTimeoutMs,
        ProjectContext.WILDCARD,
        ProjectContext.WILDCARD,
        Map.of());
  }

  /** Q02 既有 13 参构造：无自定义附加头。 */
  public McpServerConfig(
      String name,
      String transport,
      String command,
      Map<String, String> env,
      String url,
      String credentialRef,
      String authHeaderName,
      String authScheme,
      boolean enabled,
      int connectTimeoutMs,
      int readTimeoutMs,
      String projectId,
      String targetEnv) {
    this(
        name,
        transport,
        command,
        env,
        url,
        credentialRef,
        authHeaderName,
        authScheme,
        enabled,
        connectTimeoutMs,
        readTimeoutMs,
        projectId,
        targetEnv,
        Map.of());
  }

  public McpServerConfig {
    // 防御性拷贝为不可变 Map：env() / headers() 返回内部表示不泄露（对齐 NotifyTarget 先例，清 EI_EXPOSE_REP/REP2）
    env = (env == null) ? Map.of() : Map.copyOf(env);
    headers = (headers == null) ? Map.of() : Map.copyOf(headers);
    connectTimeoutMs = connectTimeoutMs > 0 ? connectTimeoutMs : 10_000;
    readTimeoutMs = readTimeoutMs > 0 ? readTimeoutMs : 30_000;
    authHeaderName =
        (authHeaderName == null || authHeaderName.isBlank()) ? "Authorization" : authHeaderName;
    authScheme = (authScheme == null) ? "Bearer" : authScheme;
    projectId = ProjectContext.validateScopeOrWildcard("projectId", projectId);
    targetEnv = ProjectContext.validateScopeOrWildcard("env", targetEnv);
  }

  /** 解析后的传输类型；无法解析按 stdio（既有默认）。 */
  public McpTransportType transportType() {
    try {
      return McpTransportType.parse(transport);
    } catch (IllegalArgumentException unsupported) {
      return McpTransportType.STDIO;
    }
  }
}

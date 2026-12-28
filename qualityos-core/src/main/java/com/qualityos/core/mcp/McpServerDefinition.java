package com.qualityos.core.mcp;

import com.qualityos.core.project.ProjectContext;
import java.time.Instant;
import java.util.Map;

/**
 * 一个 MCP 服务的配置定义（028 + PRD-Q02，不可变）。只保存受控凭据引用 {@code credentialRef}，<b>零明文</b>。
 *
 * @param name 全局唯一名
 * @param transport 传输类型
 * @param enabled 是否启用
 * @param command stdio 启动命令（Streamable HTTP 时为空）
 * @param env stdio 环境变量（仅安全配置或引用）
 * @param url Streamable HTTP 端点（stdio 时为空，严禁含 userInfo）
 * @param credentialRef 受控凭据引用（{@code env:XXX} 或 {@code config:XXX}）
 * @param authHeaderName 认证头名
 * @param authScheme 认证前缀（空串表示裸值）
 * @param connectTimeoutMs 连接超时
 * @param readTimeoutMs 读取 / 请求超时
 * @param source 配置来源
 * @param createdBy 创建者
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 * @param projectId 所属项目标识（{@code *} 表示 SHARED 全局共享）
 * @param targetEnv 所属环境标识（{@code *} 表示 SHARED 全局共享）
 */
public record McpServerDefinition(
    String name,
    McpTransportType transport,
    boolean enabled,
    String command,
    Map<String, String> env,
    String url,
    String credentialRef,
    String authHeaderName,
    String authScheme,
    int connectTimeoutMs,
    int readTimeoutMs,
    McpServerSource source,
    String createdBy,
    Instant createdAt,
    Instant updatedAt,
    String projectId,
    String targetEnv) {

  /** 默认连接超时。 */
  public static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;

  /** 默认读取超时。 */
  public static final int DEFAULT_READ_TIMEOUT_MS = 30_000;

  /** 默认认证头。 */
  public static final String DEFAULT_AUTH_HEADER = "Authorization";

  /** 默认认证前缀。 */
  public static final String DEFAULT_AUTH_SCHEME = "Bearer";

  public McpServerDefinition {
    env = (env == null) ? Map.of() : Map.copyOf(env);
    authHeaderName =
        (authHeaderName == null || authHeaderName.isBlank()) ? DEFAULT_AUTH_HEADER : authHeaderName;
    authScheme = (authScheme == null) ? DEFAULT_AUTH_SCHEME : authScheme;
    transport = (transport == null) ? McpTransportType.STDIO : transport;
    source = (source == null) ? McpServerSource.DATABASE : source;
    projectId = ProjectContext.validateScopeOrWildcard("projectId", projectId);
    targetEnv = ProjectContext.validateScopeOrWildcard("env", targetEnv);
  }

  /** 067 前既有 15 参构造：默认 SHARED（* / *）。 */
  public McpServerDefinition(
      String name,
      McpTransportType transport,
      boolean enabled,
      String command,
      Map<String, String> env,
      String url,
      String credentialRef,
      String authHeaderName,
      String authScheme,
      int connectTimeoutMs,
      int readTimeoutMs,
      McpServerSource source,
      String createdBy,
      Instant createdAt,
      Instant updatedAt) {
    this(
        name,
        transport,
        enabled,
        command,
        env,
        url,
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

  /** 是否在指定活动项目上下文下可见：SHARED（全通配）或严格匹配 (projectId, env)。 */
  public boolean isVisibleIn(ProjectContext active) {
    if (ProjectContext.WILDCARD.equals(projectId) && ProjectContext.WILDCARD.equals(targetEnv)) {
      return true;
    }
    ProjectContext effective = active == null ? ProjectContext.DEFAULT : active;
    boolean projectMatch =
        ProjectContext.WILDCARD.equals(projectId) || projectId.equals(effective.projectId());
    boolean envMatch =
        ProjectContext.WILDCARD.equals(targetEnv) || targetEnv.equals(effective.env());
    return projectMatch && envMatch;
  }
}

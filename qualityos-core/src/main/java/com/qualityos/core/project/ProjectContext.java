package com.qualityos.core.project;

import java.util.regex.Pattern;

/**
 * 项目与环境多空间隔离的不可变上下文（PRD-Q02）。
 *
 * <p>运行时活动上下文只允许具体标识（正则 {@code ^[a-z0-9][a-z0-9_-]{0,63}$}），严禁把通配符 {@code *} 当作活动上下文； {@code *}
 * 仅允许用于沙箱白名单基线、MCP 共享配置及令牌授权清单。
 *
 * @param projectId 业务项目标识（缺省 {@link #DEFAULT_PROJECT_ID}）
 * @param env 目标环境标识（缺省 {@link #DEFAULT_ENV}）
 */
public record ProjectContext(String projectId, String env) {

  public static final String DEFAULT_PROJECT_ID = "default";
  public static final String DEFAULT_ENV = "local";
  public static final String WILDCARD = "*";

  private static final int MAX_IDENTIFIER_LENGTH = 64;
  private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,63}$");

  public static final ProjectContext DEFAULT = new ProjectContext(DEFAULT_PROJECT_ID, DEFAULT_ENV);

  public ProjectContext {
    validateIdentifier("projectId", projectId);
    validateIdentifier("env", env);
  }

  /** 按缺省值构造（单机兼容路径：空/空白落回 default / local）。 */
  public static ProjectContext ofOrDefault(String projectId, String env) {
    String effectiveProject =
        (projectId == null || projectId.isBlank()) ? DEFAULT_PROJECT_ID : projectId.trim();
    String effectiveEnv = (env == null || env.isBlank()) ? DEFAULT_ENV : env.trim();
    return new ProjectContext(effectiveProject, effectiveEnv);
  }

  /** 校验活动标识（不含通配符 *）。 */
  public static void validateIdentifier(String fieldName, String value) {
    if (value == null || value.isBlank()) {
      throw ProjectScopeViolationException.badRequest("MISSING_PROJECT_SCOPE", fieldName + " 不能为空");
    }
    if (value.length() > MAX_IDENTIFIER_LENGTH || !IDENTIFIER_PATTERN.matcher(value).matches()) {
      throw ProjectScopeViolationException.badRequest(
          "INVALID_PROJECT_SCOPE", fieldName + " 格式非法（仅允许 [a-z0-9][a-z0-9_-]{0,63}）");
    }
  }

  /** 校验配置/规则里的作用域值（允许具体标识或通配符 {@code *}）。 */
  public static String validateScopeOrWildcard(String fieldName, String value) {
    if (value == null || value.isBlank()) {
      return WILDCARD;
    }
    String trimmed = value.trim();
    if (WILDCARD.equals(trimmed)) {
      return WILDCARD;
    }
    validateIdentifier(fieldName, trimmed);
    return trimmed;
  }

  /** 是否属于单机默认本地环境（用于兼容存量零配置单测）。 */
  public boolean isDefaultLocal() {
    return DEFAULT_PROJECT_ID.equals(projectId) && DEFAULT_ENV.equals(env);
  }
}

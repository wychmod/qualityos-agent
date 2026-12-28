package com.qualityos.core.sandbox;

import com.qualityos.core.project.ProjectContext;

/**
 * 写入白名单的意图（新增或更新的入参）。
 *
 * @param type 类型
 * @param value 原始输入值
 * @param description 可选说明
 * @param projectId 作用域项目（缺省 {@code *}）
 * @param env 作用域环境（缺省 {@code *}）
 */
public record WhitelistCommand(
    WhitelistType type, String value, String description, String projectId, String env) {

  public WhitelistCommand {
    projectId = ProjectContext.validateScopeOrWildcard("projectId", projectId);
    env = ProjectContext.validateScopeOrWildcard("env", env);
    boolean projectWildcard = ProjectContext.WILDCARD.equals(projectId);
    boolean envWildcard = ProjectContext.WILDCARD.equals(env);
    if (projectWildcard != envWildcard) {
      throw new IllegalArgumentException("projectId 与 env 必须同时为 '*'（全局基线）或同时指定具体标识");
    }
  }

  /** 067 前既有 3 参构造：默认归属全局基线（* / *）。 */
  public WhitelistCommand(WhitelistType type, String value, String description) {
    this(type, value, description, ProjectContext.WILDCARD, ProjectContext.WILDCARD);
  }
}

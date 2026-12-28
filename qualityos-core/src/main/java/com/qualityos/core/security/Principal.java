package com.qualityos.core.security;

import com.qualityos.core.project.ProjectContext;
import java.util.Set;

/**
 * 服务端确认过的调用者。请求体里的 {@code userId} 和未签名请求头不能构造出已认证主体。
 *
 * @param id 主体标识
 * @param type 主体种类
 * @param roles 角色集合
 * @param allowedAgents 被显式授权的 Agent 名
 * @param allowedProjects PRD-Q02：被授权的项目标识集合（{@code *} 表示通配，空集表示拒绝全部）
 * @param allowedEnvs PRD-Q02：被授权的环境标识集合（{@code *} 表示通配，空集表示拒绝全部）
 */
public record Principal(
    String id,
    PrincipalType type,
    Set<String> roles,
    Set<String> allowedAgents,
    Set<String> allowedProjects,
    Set<String> allowedEnvs) {

  private static final Set<String> WILDCARD_SET = Set.of(ProjectContext.WILDCARD);

  public static final Principal ANONYMOUS =
      new Principal("anonymous", PrincipalType.ANONYMOUS, Set.of(), Set.of(), Set.of(), Set.of());

  public Principal {
    roles = (roles == null) ? Set.of() : Set.copyOf(roles);
    allowedAgents = (allowedAgents == null) ? Set.of() : Set.copyOf(allowedAgents);
    allowedProjects = (allowedProjects == null) ? Set.of() : Set.copyOf(allowedProjects);
    allowedEnvs = (allowedEnvs == null) ? Set.of() : Set.copyOf(allowedEnvs);
  }

  /** 067 前既有 4 参构造：单机兼容默认允许全部项目与环境（* / *）。 */
  public Principal(String id, PrincipalType type, Set<String> roles, Set<String> allowedAgents) {
    this(id, type, roles, allowedAgents, WILDCARD_SET, WILDCARD_SET);
  }

  /** 已验证且不是匿名。 */
  public boolean isAuthenticated() {
    return type != null && type != PrincipalType.ANONYMOUS && id != null && !id.isBlank();
  }

  /** 管理员，或带 ADMIN 角色。 */
  public boolean isAdmin() {
    return type == PrincipalType.ADMIN || roles.contains("ADMIN");
  }

  /** PRD-Q02：当前主体是否获准访问给定 (projectId, env)；任一集合为空均 fail-closed 拒绝。 */
  public boolean permitsProject(String projectId, String env) {
    if (projectId == null || env == null) {
      return false;
    }
    boolean projectAllowed =
        allowedProjects.contains(ProjectContext.WILDCARD) || allowedProjects.contains(projectId);
    boolean envAllowed = allowedEnvs.contains(ProjectContext.WILDCARD) || allowedEnvs.contains(env);
    return projectAllowed && envAllowed;
  }
}

package com.qualityos.web.project;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.project.ProjectScopeViolationException;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import jakarta.servlet.http.HttpServletRequest;

/**
 * PRD-Q02：HTTP 请求头（{@code X-Project-Id}/{@code X-Env}）与请求体作用域字段的对账与作用域授权工具。
 *
 * <ul>
 *   <li>请求头与请求体同时给出但值不一致 → 400（{@code PROJECT_SCOPE_CONFLICT}）；
 *   <li>仅请求体给出时校验格式（非法 → 400）并校验主体权限（越权 → 403），再绑定 {@link ProjectContextHolder}；
 *   <li>管理写接口（白名单 / MCP）对目标 {@code (projectId, env)} 单独做作用域归属与通配符权限校验。
 * </ul>
 */
public final class ProjectScopeRequestSupport {

  private static final String CONFLICT_CODE = "PROJECT_SCOPE_CONFLICT";

  private ProjectScopeRequestSupport() {}

  /** 对账业务端点（建会话 / 发起运行）的请求头与请求体作用域，并返回必须 try-with-resources 关闭的作用域句柄。 */
  public static ProjectContextHolder.Scope reconcile(
      HttpServletRequest httpRequest,
      String bodyProjectId,
      String bodyEnv,
      Principal principal,
      boolean enforced) {
    String headerProject =
        httpRequest == null
            ? null
            : trimToNull(httpRequest.getHeader(ProjectContextFilter.HEADER_PROJECT_ID));
    String headerEnv =
        httpRequest == null
            ? null
            : trimToNull(httpRequest.getHeader(ProjectContextFilter.HEADER_ENV));
    String reqProject = trimToNull(bodyProjectId);
    String reqEnv = trimToNull(bodyEnv);

    if (reqProject != null) {
      ProjectContext.validateIdentifier("projectId", reqProject);
      if (headerProject != null && !headerProject.equals(reqProject)) {
        throw ProjectScopeViolationException.badRequest(
            CONFLICT_CODE, "请求头 X-Project-Id 与请求体 projectId 冲突");
      }
    }
    if (reqEnv != null) {
      ProjectContext.validateIdentifier("env", reqEnv);
      if (headerEnv != null && !headerEnv.equals(reqEnv)) {
        throw ProjectScopeViolationException.badRequest(CONFLICT_CODE, "请求头 X-Env 与请求体 env 冲突");
      }
    }

    ProjectContext active = ProjectContextHolder.current();
    String effectiveProject =
        (headerProject == null && reqProject != null) ? reqProject : active.projectId();
    String effectiveEnv = (headerEnv == null && reqEnv != null) ? reqEnv : active.env();
    ProjectContext resolved = new ProjectContext(effectiveProject, effectiveEnv);

    if (isUnauthorized(principal, enforced, resolved.projectId(), resolved.env())) {
      throw new ForbiddenException(
          "Access denied for project=" + resolved.projectId() + ", env=" + resolved.env());
    }
    return ProjectContextHolder.open(resolved);
  }

  private static boolean isUnauthorized(
      Principal principal, boolean enforced, String projectId, String env) {
    boolean authenticated = principal != null && principal.isAuthenticated();
    if (!enforced || !authenticated) {
      return false;
    }
    return !principal.permitsProject(projectId, env);
  }

  /** 判断主体是否拥有全局通配项目与环境管理权限（allowedProjects 含 * 且 allowedEnvs 含 *）。 */
  public static boolean hasGlobalScopeGrant(Principal principal) {
    if (principal == null || !principal.isAuthenticated()) {
      return false;
    }
    return principal.allowedProjects().contains(ProjectContext.WILDCARD)
        && principal.allowedEnvs().contains(ProjectContext.WILDCARD);
  }

  /**
   * 校验管理写操作（白名单 / MCP 增改删）的目标作用域是否合法且授权。
   *
   * <p>规则：
   *
   * <ol>
   *   <li>若请求头显式指定了 {@code X-Project-Id}/{@code X-Env} 且与具体目标作用域冲突 → 400；
   *   <li>若目标为通配 {@code *}（任一维度）且处于 {@code enforced} 模式，调用方必须具备全局通配授权，否则 403；
   *   <li>若目标为具体作用域，必须与当前活动上下文匹配（非全局通配管理员不可跨项目写入），且在 {@code enforced} 下主体必须被授予该作用域。
   * </ol>
   */
  public static void requireManageableTargetScope(
      HttpServletRequest httpRequest,
      Principal principal,
      boolean enforced,
      String targetProjectId,
      String targetEnv) {
    String normProject = ProjectContext.validateScopeOrWildcard("projectId", targetProjectId);
    String normEnv = ProjectContext.validateScopeOrWildcard("env", targetEnv);

    String headerProject =
        httpRequest == null
            ? null
            : trimToNull(httpRequest.getHeader(ProjectContextFilter.HEADER_PROJECT_ID));
    String headerEnv =
        httpRequest == null
            ? null
            : trimToNull(httpRequest.getHeader(ProjectContextFilter.HEADER_ENV));
    boolean projectWildcard = ProjectContext.WILDCARD.equals(normProject);
    boolean envWildcard = ProjectContext.WILDCARD.equals(normEnv);

    if (!projectWildcard && headerProject != null && !headerProject.equals(normProject)) {
      throw ProjectScopeViolationException.badRequest(
          CONFLICT_CODE, "请求头 X-Project-Id 与目标作用域 projectId 冲突");
    }
    if (!envWildcard && headerEnv != null && !headerEnv.equals(normEnv)) {
      throw ProjectScopeViolationException.badRequest(CONFLICT_CODE, "请求头 X-Env 与目标作用域 env 冲突");
    }

    if (projectWildcard || envWildcard) {
      if (enforced && !hasGlobalScopeGrant(principal)) {
        throw new ForbiddenException("写入全局/通配作用域规则需要全局项目与环境授权");
      }
      return;
    }

    ProjectContext active = ProjectContextHolder.current();
    boolean sameAsActive = active.projectId().equals(normProject) && active.env().equals(normEnv);
    boolean globalAdmin = hasGlobalScopeGrant(principal);
    if (!sameAsActive && !globalAdmin) {
      throw new ForbiddenException("禁止跨项目/环境操作非当前作用域资源");
    }
    if (isUnauthorized(principal, enforced, normProject, normEnv)) {
      throw new ForbiddenException("Access denied for project=" + normProject + ", env=" + normEnv);
    }
  }

  /** 判断某条带作用域的资源（支持 * 通配）是否对当前活动上下文与主体可读。 */
  public static boolean isReadableInScope(
      Principal principal, boolean enforced, String resourceProjectId, String resourceEnv) {
    String normProject = ProjectContext.validateScopeOrWildcard("projectId", resourceProjectId);
    String normEnv = ProjectContext.validateScopeOrWildcard("env", resourceEnv);
    boolean projectWildcard = ProjectContext.WILDCARD.equals(normProject);
    boolean envWildcard = ProjectContext.WILDCARD.equals(normEnv);
    if (projectWildcard && envWildcard) {
      return true;
    }
    ProjectContext active = ProjectContextHolder.current();
    boolean projectMatch = projectWildcard || normProject.equals(active.projectId());
    boolean envMatch = envWildcard || normEnv.equals(active.env());
    if (!projectMatch || !envMatch) {
      return false;
    }
    boolean authenticated = principal != null && principal.isAuthenticated();
    if (!enforced || !authenticated) {
      return true;
    }
    boolean pOk =
        projectWildcard
            || principal.allowedProjects().contains(ProjectContext.WILDCARD)
            || principal.allowedProjects().contains(normProject);
    boolean eOk =
        envWildcard
            || principal.allowedEnvs().contains(ProjectContext.WILDCARD)
            || principal.allowedEnvs().contains(normEnv);
    return pOk && eOk;
  }

  private static String trimToNull(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    return value.trim();
  }
}

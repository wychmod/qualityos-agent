package com.qualityos.web.project;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.project.ProjectScopeViolationException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 项目与环境作用域入口过滤器（PRD-Q02）：紧跟 {@code AuthenticationFilter} 之后执行。
 *
 * <ol>
 *   <li>解析 {@code X-Project-Id} / {@code X-Env}；非法字符立即返回 400（日志前做字面量 CRLF 净化）；
 *   <li>在 {@code qualityos.project.enforce-explicit=true} 下缺失任一请求头直接返回 400；
 *   <li>若已认证主体在 {@code security.mode=enforced} 下无权访问目标 {@code (projectId, env)}，在进入 Controller /
 *       AgentService 之前直接返回 403（零模型调用、零工具执行）；
 *   <li>打开 {@link ProjectContextHolder#open(ProjectContext)} 同步写入 MDC 并在 {@code finally} 严格恢复。
 * </ol>
 */
@SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification = "ObjectMapper 与配置对象是容器共享协作者，过滤器不向外暴露。")
public class ProjectContextFilter extends OncePerRequestFilter {

  public static final String HEADER_PROJECT_ID = "X-Project-Id";
  public static final String HEADER_ENV = "X-Env";

  private static final String API_ROOT = "/api";
  private static final String API_PREFIX = "/api/";
  private static final String HEALTH_PATH = "/api/v1/health";
  private static final String INFO_PATH = "/api/v1/info";

  private static final Logger LOG = LoggerFactory.getLogger(ProjectContextFilter.class);

  private final ProjectScopeProperties projectProperties;
  private final SecurityProperties securityProperties;
  private final ObjectMapper objectMapper;

  public ProjectContextFilter(
      ProjectScopeProperties projectProperties,
      SecurityProperties securityProperties,
      ObjectMapper objectMapper) {
    this.projectProperties =
        projectProperties == null ? ProjectScopeProperties.defaults() : projectProperties;
    this.securityProperties = securityProperties;
    this.objectMapper = objectMapper;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    if (!isApi(request) || isPublicHealthOrInfo(request)) {
      filterChain.doFilter(request, response);
      return;
    }
    String rawProject = request.getHeader(HEADER_PROJECT_ID);
    String rawEnv = request.getHeader(HEADER_ENV);
    ProjectContext context;
    try {
      context = resolveContext(rawProject, rawEnv);
    } catch (ProjectScopeViolationException ex) {
      LOG.warn("Rejected invalid project scope header: {}", sanitize(ex.getMessage()));
      writeError(response, ex.httpStatus(), ex.getMessage());
      return;
    }

    Principal principal = PrincipalContext.current();
    if (isProjectForbidden(principal, context)) {
      LOG.warn(
          "Forbidden project scope: {}",
          sanitize(principal.id() + " -> " + context.projectId() + "/" + context.env()));
      writeError(
          response,
          HttpServletResponse.SC_FORBIDDEN,
          "Access denied for project=" + context.projectId() + ", env=" + context.env());
      return;
    }

    try (ProjectContextHolder.Scope ignored = ProjectContextHolder.open(context)) {
      filterChain.doFilter(request, response);
    }
  }

  private boolean isProjectForbidden(Principal principal, ProjectContext context) {
    if (securityProperties == null || !securityProperties.enforced()) {
      return false;
    }
    if (!principal.isAuthenticated()) {
      return false;
    }
    return !principal.permitsProject(context.projectId(), context.env());
  }

  private ProjectContext resolveContext(String rawProject, String rawEnv) {
    boolean projectBlank = rawProject == null || rawProject.isBlank();
    boolean envBlank = rawEnv == null || rawEnv.isBlank();
    boolean missingAny = projectBlank || envBlank;
    if (projectProperties.enforceExplicit() && missingAny) {
      throw ProjectScopeViolationException.badRequest(
          "MISSING_PROJECT_SCOPE", "X-Project-Id 与 X-Env 在多项目强制模式下必填");
    }
    String effectiveProject =
        projectBlank ? projectProperties.defaultProjectId() : rawProject.trim();
    String effectiveEnv = envBlank ? projectProperties.defaultEnv() : rawEnv.trim();
    return new ProjectContext(effectiveProject, effectiveEnv);
  }

  private static boolean isApi(HttpServletRequest request) {
    String path = request.getRequestURI();
    return path != null && (API_ROOT.equals(path) || path.startsWith(API_PREFIX));
  }

  private static boolean isPublicHealthOrInfo(HttpServletRequest request) {
    String path = request.getRequestURI();
    return HEALTH_PATH.equals(path) || INFO_PATH.equals(path);
  }

  private void writeError(HttpServletResponse response, int status, String message)
      throws IOException {
    response.setStatus(status);
    response.setHeader("Cache-Control", "no-store");
    response.setContentType("application/json");
    objectMapper.writeValue(response.getOutputStream(), ApiResponse.error(status, message));
  }

  private static String sanitize(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}

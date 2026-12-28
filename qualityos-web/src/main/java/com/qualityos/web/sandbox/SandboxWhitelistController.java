package com.qualityos.web.sandbox;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.sandbox.SandboxWhitelistAdmin;
import com.qualityos.core.sandbox.WhitelistCommand;
import com.qualityos.core.sandbox.WhitelistEntry;
import com.qualityos.core.sandbox.WhitelistType;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.project.ProjectScopeRequestSupport;
import com.qualityos.web.sandbox.dto.WhitelistEntryRequest;
import com.qualityos.web.sandbox.dto.WhitelistEntryResponse;
import com.qualityos.web.sandbox.dto.WhitelistUpdateRequest;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sandbox 白名单管理端点（specs/008 & PRD-Q02）。
 *
 * <p>在 {@code security.mode=enforced} 下强制校验管理员身份与项目/环境作用域授权：禁止未认证调用、禁止跨项目读写、禁止无全局通配授权的主体写入 {@code *
 * / *} 全局基线。
 */
@RestController
@RequestMapping("/api/v1/sandbox/whitelist")
@ConditionalOnProperty(
    name = "qualityos.sandbox.admin.enabled",
    havingValue = "true",
    matchIfMissing = true)
@SuppressFBWarnings(
    value = {"EI_EXPOSE_REP2", "SPRING_ENDPOINT"},
    justification =
        "EI_EXPOSE_REP2：admin / authorizer 是容器内共享单例，本类不返回、不修改其内部状态。"
            + "SPRING_ENDPOINT：enforced 模式下每个端点先经 AccessAuthorizer.requireAdmin 与项目作用域校验。")
public class SandboxWhitelistController {

  private final SandboxWhitelistAdmin admin;
  private final AccessAuthorizer authorizer;
  private final boolean enforced;

  public SandboxWhitelistController(SandboxWhitelistAdmin admin) {
    this(admin, new DefaultAccessAuthorizer(true), false);
  }

  @Autowired
  public SandboxWhitelistController(
      SandboxWhitelistAdmin admin,
      AccessAuthorizer authorizer,
      SecurityProperties securityProperties) {
    this(admin, authorizer, securityProperties != null && securityProperties.enforced());
  }

  SandboxWhitelistController(
      SandboxWhitelistAdmin admin, AccessAuthorizer authorizer, boolean enforced) {
    this.admin = admin;
    this.authorizer = authorizer == null ? new DefaultAccessAuthorizer(true) : authorizer;
    this.enforced = enforced;
  }

  /** 列表；{@code type} 缺省返回全部，按当前项目/环境作用域过滤（全局管理员在 default/local 可见全量）。 */
  @GetMapping
  public ApiResponse<List<WhitelistEntryResponse>> list(
      @RequestParam(required = false) WhitelistType type) {
    Principal principal = requireAdminIfEnforced();
    ProjectContext active = ProjectContextHolder.current();
    boolean showAll =
        active.isDefaultLocal()
            && (!enforced || ProjectScopeRequestSupport.hasGlobalScopeGrant(principal));
    return ApiResponse.ok(
        admin.list(type).stream()
            .filter(
                entry ->
                    showAll
                        || ProjectScopeRequestSupport.isReadableInScope(
                            principal, enforced, entry.projectId(), entry.env()))
            .map(WhitelistEntryResponse::from)
            .toList());
  }

  /** 单条详情。 */
  @GetMapping("/{id}")
  public ApiResponse<WhitelistEntryResponse> get(@PathVariable long id) {
    Principal principal = requireAdminIfEnforced();
    WhitelistEntry entry = admin.get(id);
    if (!canRead(principal, entry)) {
      throw new ForbiddenException("无权访问非当前项目/环境白名单条目");
    }
    return ApiResponse.ok(WhitelistEntryResponse.from(entry));
  }

  /** 新增；成功返回 201。 */
  @PostMapping
  public ResponseEntity<ApiResponse<WhitelistEntryResponse>> add(
      @RequestBody WhitelistEntryRequest request, HttpServletRequest httpRequest) {
    Principal principal = requireAdminIfEnforced();
    ProjectContext active = ProjectContextHolder.current();
    boolean bodyScopeOmitted =
        (request.projectId() == null || request.projectId().isBlank())
            && (request.env() == null || request.env().isBlank());
    String targetProject =
        bodyScopeOmitted
            ? (active.isDefaultLocal() ? ProjectContext.WILDCARD : active.projectId())
            : request.projectId();
    String targetEnv =
        bodyScopeOmitted
            ? (active.isDefaultLocal() ? ProjectContext.WILDCARD : active.env())
            : request.env();
    ProjectScopeRequestSupport.requireManageableTargetScope(
        httpRequest, principal, enforced, targetProject, targetEnv);
    WhitelistEntry created =
        admin.add(
            new WhitelistCommand(
                request.type(), request.value(), request.description(), targetProject, targetEnv));
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(ApiResponse.ok(WhitelistEntryResponse.from(created)));
  }

  /** 修改值与说明；{@code type} 不可变。请求体若携带 type 会被忽略。 */
  @PutMapping("/{id}")
  public ApiResponse<WhitelistEntryResponse> update(
      @PathVariable long id,
      @RequestBody WhitelistUpdateRequest request,
      HttpServletRequest httpRequest) {
    Principal principal = requireAdminIfEnforced();
    WhitelistEntry existing = admin.get(id);
    if (existing != null) {
      ProjectScopeRequestSupport.requireManageableTargetScope(
          httpRequest, principal, enforced, existing.projectId(), existing.env());
    }
    return ApiResponse.ok(
        WhitelistEntryResponse.from(admin.update(id, request.value(), request.description())));
  }

  /** 删除；用 200 + 空 data 而非 204，保持响应信封形状恒定。 */
  @DeleteMapping("/{id}")
  public ApiResponse<Void> delete(@PathVariable long id, HttpServletRequest httpRequest) {
    Principal principal = requireAdminIfEnforced();
    WhitelistEntry existing = admin.get(id);
    if (existing != null) {
      ProjectScopeRequestSupport.requireManageableTargetScope(
          httpRequest, principal, enforced, existing.projectId(), existing.env());
    }
    admin.delete(id);
    return ApiResponse.ok(null);
  }

  private Principal requireAdminIfEnforced() {
    Principal current = PrincipalContext.current();
    if (enforced) {
      return authorizer.requireAdmin(current);
    }
    return current;
  }

  private boolean canRead(Principal principal, WhitelistEntry entry) {
    ProjectContext active = ProjectContextHolder.current();
    boolean allowGlobalRead =
        !enforced || ProjectScopeRequestSupport.hasGlobalScopeGrant(principal);
    if (active.isDefaultLocal() && allowGlobalRead) {
      return true;
    }
    return ProjectScopeRequestSupport.isReadableInScope(
        principal, enforced, entry.projectId(), entry.env());
  }
}

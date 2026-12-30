package com.qualityos.web.api;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowValidationException;
import com.qualityos.core.workflow.WorkflowVars;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.project.ProjectScopeRequestSupport;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 确定性 QA 工作流的注册、启动、查询、取消与续跑。 */
@RestController
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "本组端点先过 AccessAuthorizer（注册要求 requireAdmin，其余 requireAuthenticated），"
            + "再按主体 permitsProject 与对象级项目范围拒绝越权；"
            + "SPRING_ENDPOINT 是无认证部署前提的通用提示，不适用于本控制器。")
public class WorkflowApiController {

  private static final int DEFAULT_LIMIT = 50;

  private final WorkflowEngine engine;
  private final AccessAuthorizer authorizer;
  private final boolean enforced;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：WorkflowEngine 与 AccessAuthorizer 是注入的共享协作者，本类不返回也不修改其内部集合。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public WorkflowApiController(
      WorkflowEngine engine, AccessAuthorizer authorizer, SecurityProperties security) {
    this.engine = engine;
    this.authorizer = authorizer;
    this.enforced = security != null && security.enforced();
  }

  @PostMapping("/api/v1/workflows")
  public ApiResponse<WorkflowDefinition> register(
      HttpServletRequest request, @RequestBody(required = false) WorkflowDocumentBody body) {
    try (ProjectContextHolder.Scope ignored = authorize(request, body, true)) {
      if (body == null || body.document() == null || body.document().isBlank()) {
        throw new WorkflowValidationException("工作流定义不能为空");
      }
      ProjectContext active = ProjectContextHolder.current();
      return ApiResponse.ok(engine.register(active.projectId(), body.document(), true));
    }
  }

  @GetMapping("/api/v1/workflows")
  public ApiResponse<List<WorkflowDefinition>> listDefinitions(HttpServletRequest request) {
    try (ProjectContextHolder.Scope ignored = authorize(request, null)) {
      return ApiResponse.ok(engine.listDefinitions(ProjectContextHolder.current().projectId()));
    }
  }

  @PostMapping("/api/v1/workflows/{name}/runs")
  public ApiResponse<WorkflowRunDetail> start(
      HttpServletRequest request,
      @PathVariable String name,
      @RequestBody(required = false) WorkflowStartBody body) {
    try (ProjectContextHolder.Scope ignored = authorize(request, body)) {
      ProjectContext active = ProjectContextHolder.current();
      WorkflowStartBody values = body == null ? WorkflowStartBody.empty() : body;
      boolean async = Boolean.TRUE.equals(values.async());
      return ApiResponse.ok(
          visible(
              engine.start(
                  new WorkflowStartRequest(
                      active.projectId(),
                      active.env(),
                      name,
                      values.vars(),
                      values.maxTotalTokens(),
                      values.maxTimeoutSeconds(),
                      values.callbackUrl(),
                      async,
                      values.traceId()))));
    }
  }

  @GetMapping("/api/v1/workflow-runs")
  public ApiResponse<List<WorkflowRun>> listRuns(
      HttpServletRequest request,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String workflowName,
      @RequestParam(required = false) Integer limit) {
    try (ProjectContextHolder.Scope ignored = authorize(request, null)) {
      ProjectContext active = ProjectContextHolder.current();
      int size = limit == null ? DEFAULT_LIMIT : limit;
      return ApiResponse.ok(
          engine.listRuns(active.projectId(), active.env(), status, workflowName, size));
    }
  }

  @GetMapping("/api/v1/workflow-runs/{workflowRunId}")
  public ApiResponse<WorkflowRunDetail> getRun(
      HttpServletRequest request, @PathVariable String workflowRunId) {
    try (ProjectContextHolder.Scope ignored = authorize(request, null)) {
      return ApiResponse.ok(requireVisible(engine.getRun(workflowRunId)));
    }
  }

  @PostMapping("/api/v1/workflow-runs/{workflowRunId}/cancel")
  public ApiResponse<WorkflowRunDetail> cancel(
      HttpServletRequest request, @PathVariable String workflowRunId) {
    try (ProjectContextHolder.Scope ignored = authorize(request, null)) {
      requireVisible(engine.getRun(workflowRunId));
      return ApiResponse.ok(visible(engine.cancel(workflowRunId)));
    }
  }

  @PostMapping("/api/v1/workflow-runs/{workflowRunId}/resume")
  public ApiResponse<WorkflowRunDetail> resume(
      HttpServletRequest request, @PathVariable String workflowRunId) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    WorkflowRunDetail current = engine.getRun(workflowRunId);
    WorkflowRun run = current.run();
    ProjectContext saved = ProjectContext.ofOrDefault(run.projectId(), run.env());
    // 恢复必须以 Run 落库的作用域为准，不能沿用请求头或线程默认作用域，否则子运行与工具审计会落到错误项目。
    try (ProjectContextHolder.Scope ignored = ProjectContextHolder.open(saved)) {
      if (!principal.permitsProject(saved.projectId(), saved.env())) {
        throw new ForbiddenException("无权访问项目 " + saved.projectId());
      }
      requireVisible(current);
      return ApiResponse.ok(visible(engine.resume(workflowRunId)));
    }
  }

  private ProjectContextHolder.Scope authorize(HttpServletRequest request, Scoped body) {
    return authorize(request, body, false);
  }

  private ProjectContextHolder.Scope authorize(
      HttpServletRequest request, Scoped body, boolean requireAdmin) {
    Principal principal =
        requireAdmin
            ? authorizer.requireAdmin(PrincipalContext.current())
            : authorizer.requireAuthenticated(PrincipalContext.current());
    String projectId = body == null ? null : body.projectId();
    String env = body == null ? null : body.env();
    ProjectContextHolder.Scope scope =
        ProjectScopeRequestSupport.reconcile(request, projectId, env, principal, enforced);
    ProjectContext active = ProjectContextHolder.current();
    if (!principal.permitsProject(active.projectId(), active.env())) {
      scope.close();
      throw new ForbiddenException("无权访问项目 " + active.projectId());
    }
    return scope;
  }

  private WorkflowRunDetail requireVisible(WorkflowRunDetail detail) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
    WorkflowRun run = detail.run();
    if (!DefaultAccessAuthorizer.matchesProjectScope(principal, run.projectId(), run.env())) {
      throw new ForbiddenException("无权访问该工作流运行");
    }
    return visible(detail);
  }

  private static WorkflowRunDetail visible(WorkflowRunDetail detail) {
    WorkflowRun run = detail.run();
    WorkflowRun stripped =
        new WorkflowRun(
            run.workflowRunId(),
            run.workflowName(),
            run.workflowVersion(),
            run.projectId(),
            run.env(),
            run.traceId(),
            run.status(),
            run.stopReason(),
            WorkflowVars.userVars(run.varsJson()),
            run.outputJson(),
            run.callbackUrl(),
            run.maxTotalTokens(),
            run.maxTimeoutSeconds(),
            run.promptTokens(),
            run.completionTokens(),
            run.cacheReadTokens(),
            run.resumeCount(),
            run.startedAt(),
            run.finishedAt());
    return new WorkflowRunDetail(stripped, detail.nodeExecutions());
  }

  /** 注册请求。document 是 YAML 或 JSON。 */
  public record WorkflowDocumentBody(String projectId, String env, String document)
      implements Scoped {}

  /** 启动请求。vars 可以包含 agentOverrides。 */
  public record WorkflowStartBody(
      String projectId,
      String env,
      String vars,
      Boolean async,
      String callbackUrl,
      Integer maxTotalTokens,
      Integer maxTimeoutSeconds,
      String traceId)
      implements Scoped {

    private static WorkflowStartBody empty() {
      return new WorkflowStartBody(null, null, null, null, null, null, null, null);
    }
  }

  private interface Scoped {
    String projectId();

    String env();
  }
}

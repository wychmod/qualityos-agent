package com.qualityos.web.api;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalEngine;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.AccessAuthorizer;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.web.common.ApiResponse;
import com.qualityos.web.project.ProjectScopeRequestSupport;
import com.qualityos.web.security.SecurityProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 持久化评测的导入、列表、启动和查询。 */
@RestController
@SuppressFBWarnings(
    value = "SPRING_ENDPOINT",
    justification =
        "本组端点先过 AccessAuthorizer.requireAuthenticated，再按主体 permitsProject 与对象级项目范围拒绝越权；"
            + "SPRING_ENDPOINT 是无认证部署前提的通用提示，不适用于本控制器。")
public class EvalApiController {

  private static final String TARGET_AGENT = "AGENT";

  private static final String TARGET_WORKFLOW = "WORKFLOW";

  private final EvalEngine engine;
  private final AccessAuthorizer authorizer;
  private final boolean enforced;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：EvalEngine 与 AccessAuthorizer 是注入的共享协作者，本类不返回也不修改其内部集合。"
              + "撤销条件：新增暴露这些字段的 getter 或 public 字段。")
  public EvalApiController(
      EvalEngine engine, AccessAuthorizer authorizer, SecurityProperties security) {
    this.engine = engine;
    this.authorizer = authorizer;
    this.enforced = security != null && security.enforced();
  }

  @PostMapping("/api/v1/eval/datasets")
  public ApiResponse<EvalDataset> importDataset(
      HttpServletRequest request, @RequestBody(required = false) ImportDatasetBody body) {
    try (ProjectContextHolder.Scope ignored = authorize(request, body)) {
      if (body == null || body.name() == null || body.name().isBlank()) {
        throw new IllegalArgumentException("评测集名称不能为空");
      }
      if (body.taskType() == null || body.taskType().isBlank()) {
        throw new IllegalArgumentException("评测集任务类型不能为空");
      }
      EvalTaskType taskType = parseTaskType(body.taskType());
      ProjectContext active = ProjectContextHolder.current();
      EvalDataset dataset =
          new EvalDataset(
              null,
              active.projectId(),
              body.name(),
              body.version(),
              taskType,
              body.description(),
              Instant.now());
      return ApiResponse.ok(engine.importDataset(dataset, toCases(body.cases())));
    }
  }

  @GetMapping("/api/v1/eval/datasets")
  public ApiResponse<List<EvalDataset>> listDatasets(HttpServletRequest request) {
    try (ProjectContextHolder.Scope ignored = authorize(request, null)) {
      return ApiResponse.ok(engine.listDatasets(ProjectContextHolder.current().projectId()));
    }
  }

  @PostMapping("/api/v1/eval/runs")
  public ApiResponse<EvalRunDetail> start(
      HttpServletRequest request, @RequestBody(required = false) StartEvalBody body) {
    try (ProjectContextHolder.Scope ignored = authorize(request, body)) {
      StartEvalBody values = body == null ? StartEvalBody.empty() : body;
      if (values.datasetId() == null || values.datasetId().isBlank()) {
        throw new IllegalArgumentException("datasetId 不能为空");
      }
      if (values.targetName() == null || values.targetName().isBlank()) {
        throw new IllegalArgumentException("targetName 不能为空");
      }
      validateTargetType(values.targetType());
      if (values.maxTotalTokens() != null && values.maxTotalTokens() <= 0) {
        throw new IllegalArgumentException("maxTotalTokens 必须大于 0");
      }
      ProjectContext active = ProjectContextHolder.current();
      Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
      requireDataset(principal, values.datasetId(), active.env());
      requireBaseline(principal, values.baselineEvalRunId());
      return ApiResponse.ok(
          engine.runEval(
              new EvalStartRequest(
                  active.projectId(),
                  active.env(),
                  values.datasetId(),
                  values.targetType(),
                  values.targetName(),
                  values.baselineEvalRunId(),
                  values.judgeProfile(),
                  values.maxTotalTokens())));
    }
  }

  @GetMapping("/api/v1/eval/runs/{evalRunId}")
  public ApiResponse<EvalRunDetail> getRun(
      HttpServletRequest request, @PathVariable String evalRunId) {
    try (ProjectContextHolder.Scope ignored = authorize(request, null)) {
      EvalRunDetail detail = engine.getRun(evalRunId);
      Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
      if (!visible(principal, detail.run().projectId(), detail.run().env())) {
        throw new ForbiddenException("无权访问该评测运行");
      }
      return ApiResponse.ok(detail);
    }
  }

  private void requireDataset(Principal principal, String datasetId, String activeEnv) {
    EvalDataset dataset = engine.getDataset(datasetId);
    if (!visible(principal, dataset.projectId(), activeEnv)) {
      throw new ForbiddenException("无权访问该评测集");
    }
  }

  private void requireBaseline(Principal principal, String baselineEvalRunId) {
    if (baselineEvalRunId == null || baselineEvalRunId.isBlank()) {
      return;
    }
    EvalRunDetail baseline = engine.getRun(baselineEvalRunId);
    if (!visible(principal, baseline.run().projectId(), baseline.run().env())) {
      throw new ForbiddenException("无权访问该基线评测");
    }
  }

  private static boolean visible(Principal principal, String projectId, String env) {
    return DefaultAccessAuthorizer.matchesProjectScope(principal, projectId, env);
  }

  private ProjectContextHolder.Scope authorize(HttpServletRequest request, Scoped body) {
    Principal principal = authorizer.requireAuthenticated(PrincipalContext.current());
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

  private static EvalTaskType parseTaskType(String raw) {
    try {
      return EvalTaskType.valueOf(raw.trim());
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException(
          "taskType 只能是 TEST_CASE_GEN、FAILURE_TRIAGE、AUTO_HEAL 或 RISK_GATE");
    }
  }

  private static void validateTargetType(String targetType) {
    if (!TARGET_AGENT.equals(targetType) && !TARGET_WORKFLOW.equals(targetType)) {
      throw new IllegalArgumentException("targetType 只能是 AGENT 或 WORKFLOW");
    }
  }

  private static List<EvalCase> toCases(List<CaseBody> cases) {
    if (cases == null) {
      return List.of();
    }
    List<EvalCase> mapped = new ArrayList<>(cases.size());
    java.util.Set<String> keys = new java.util.HashSet<>();
    for (CaseBody item : cases) {
      if (item == null) {
        throw new IllegalArgumentException("评测题不能为空");
      }
      if (item.caseKey() == null || item.caseKey().isBlank()) {
        throw new IllegalArgumentException("评测题 caseKey 不能为空");
      }
      if (item.prompt() == null || item.prompt().isBlank()) {
        throw new IllegalArgumentException("评测题 prompt 不能为空");
      }
      if (!keys.add(item.caseKey())) {
        throw new IllegalArgumentException("评测题 caseKey 重复：" + item.caseKey());
      }
      if (item.maxTokens() != null && item.maxTokens() <= 0) {
        throw new IllegalArgumentException("评测题 maxTokens 必须大于 0");
      }
      if (item.maxLatencyMs() != null && item.maxLatencyMs() <= 0) {
        throw new IllegalArgumentException("评测题 maxLatencyMs 必须大于 0");
      }
      mapped.add(
          new EvalCase(
              null,
              null,
              item.caseKey(),
              item.prompt(),
              item.contextJson(),
              item.expectedSchema(),
              item.requiredTools(),
              item.forbiddenTools(),
              item.expectedKeywords(),
              item.rubricJson(),
              item.maxTokens(),
              item.maxLatencyMs()));
    }
    return mapped;
  }

  /** 导入请求。题目列表可以是空。 */
  public record ImportDatasetBody(
      String projectId,
      String env,
      String name,
      String version,
      String taskType,
      String description,
      List<CaseBody> cases)
      implements Scoped {

    public ImportDatasetBody {
      cases = cases == null ? List.of() : List.copyOf(cases);
    }
  }

  /** 一道题。列表在构造时复制为不可变。 */
  public record CaseBody(
      String caseKey,
      String prompt,
      String contextJson,
      String expectedSchema,
      List<String> requiredTools,
      List<String> forbiddenTools,
      List<String> expectedKeywords,
      String rubricJson,
      Integer maxTokens,
      Long maxLatencyMs) {

    public CaseBody {
      requiredTools = requiredTools == null ? List.of() : List.copyOf(requiredTools);
      forbiddenTools = forbiddenTools == null ? List.of() : List.copyOf(forbiddenTools);
      expectedKeywords = expectedKeywords == null ? List.of() : List.copyOf(expectedKeywords);
    }
  }

  /** 启动请求。 */
  public record StartEvalBody(
      String projectId,
      String env,
      String datasetId,
      String targetType,
      String targetName,
      String baselineEvalRunId,
      String judgeProfile,
      Integer maxTotalTokens)
      implements Scoped {

    private static StartEvalBody empty() {
      return new StartEvalBody(null, null, null, null, null, null, null, null);
    }
  }

  private interface Scoped {
    String projectId();

    String env();
  }
}

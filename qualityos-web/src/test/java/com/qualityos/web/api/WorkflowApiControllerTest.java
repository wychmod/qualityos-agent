package com.qualityos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowNotFoundException;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import com.qualityos.core.workflow.WorkflowValidationException;
import com.qualityos.web.GlobalExceptionHandler;
import com.qualityos.web.security.SecurityProperties;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** T015 / T018：工作流端点的项目隔离、404、注册权限与恢复作用域。standaloneSetup，不启动完整容器。 */
class WorkflowApiControllerTest {

  private static final Instant STARTED = Instant.parse("2026-12-30T00:00:00Z");
  private static final Principal ALICE =
      new Principal(
          "alice", PrincipalType.USER, Set.of(), Set.of(), Set.of("order"), Set.of("fat"));
  private static final Principal ADMIN =
      new Principal(
          "admin",
          PrincipalType.ADMIN,
          Set.of("ADMIN"),
          Set.of(),
          Set.of("order", "payment"),
          Set.of("fat", "prod"));
  private static final Principal MULTI_PROJECT =
      new Principal(
          "bob",
          PrincipalType.USER,
          Set.of(),
          Set.of(),
          Set.of("order", "payment"),
          Set.of("fat", "prod"));

  private FakeEngine engine;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    engine = new FakeEngine();
    mvc = mvcFor(engine, ADMIN, new ProjectContext("order", "fat"));
  }

  private static MockMvc mvcFor(Principal principal, ProjectContext context) {
    return mvcFor(new FakeEngine(), principal, context);
  }

  private static MockMvc mvcFor(FakeEngine fake, Principal principal, ProjectContext context) {
    WorkflowApiController controller =
        new WorkflowApiController(
            fake,
            new DefaultAccessAuthorizer(false),
            new SecurityProperties("enforced", List.of(), null, null));
    return MockMvcBuilders.standaloneSetup(controller)
        .setControllerAdvice(new GlobalExceptionHandler())
        .addFilters(new ScopeFilter(principal, context))
        .build();
  }

  @Test
  @DisplayName("跨项目运行返回 403，且已经读过该运行")
  void crossProjectRunIsForbidden() throws Exception {
    engine.stored = detail("wfr-pay", "payment", "fat", WorkflowStatus.FAILED);

    mvc.perform(get("/api/v1/workflow-runs/wfr-pay"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));
    assertThat(engine.gets).isEqualTo(1);
  }

  @Test
  @DisplayName("不存在的运行返回 404")
  void missingRunIsNotFound() throws Exception {
    engine.getFailure = new WorkflowNotFoundException("运行不存在");

    mvc.perform(get("/api/v1/workflow-runs/missing"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(jsonPath("$.message").value("运行不存在"));
  }

  @Test
  @DisplayName("图校验失败返回 400，且空文档同样 400")
  void invalidGraphIsBadRequest() throws Exception {
    engine.registerFailure = new WorkflowValidationException("普通边存在隐式环");

    mvc.perform(
            post("/api/v1/workflows")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"projectId\":\"order\",\"env\":\"fat\",\"document\":\"name: bad\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value("普通边存在隐式环"));

    mvc.perform(
            post("/api/v1/workflows")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"projectId\":\"order\",\"env\":\"fat\",\"document\":\"  \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value("工作流定义不能为空"));
  }

  @Test
  @DisplayName("非管理员注册工作流返回 403")
  void nonAdminRegisterIsForbidden() throws Exception {
    MockMvc aliceMvc = mvcFor(ALICE, new ProjectContext("order", "fat"));

    aliceMvc
        .perform(
            post("/api/v1/workflows")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"projectId\":\"order\",\"env\":\"fat\",\"document\":\"name: ok\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));
  }

  @Test
  @DisplayName("resume 以 Run 落库的 project/env 打开上下文，而不是请求线程当前作用域")
  void resumeOpensRunProjectScope() throws Exception {
    engine.stored = detail("wfr-pay", "payment", "prod", WorkflowStatus.CANCELLED);
    engine.resumed = detail("wfr-pay", "payment", "prod", WorkflowStatus.SUCCEEDED);
    MockMvc mvcHeaderOrderFat = mvcFor(engine, MULTI_PROJECT, new ProjectContext("order", "fat"));

    mvcHeaderOrderFat
        .perform(post("/api/v1/workflow-runs/wfr-pay/resume"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.run.status").value("SUCCEEDED"));
    assertThat(engine.resumedScope.projectId()).isEqualTo("payment");
    assertThat(engine.resumedScope.env()).isEqualTo("prod");
  }

  @Test
  @DisplayName("workflow run CI-Failure-Triage 返回 JSON 信封")
  void startCiFailureTriageReturnsJson() throws Exception {
    mvc.perform(
            post("/api/v1/workflows/CI-Failure-Triage/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"projectId\":\"order\",\"env\":\"fat\",\"vars\":"
                        + "\"{\\\"buildId\\\":\\\"B-1001\\\"}\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.run.workflowRunId").value("wfr-ci"))
        .andExpect(jsonPath("$.data.run.status").value("SUCCEEDED"))
        .andExpect(jsonPath("$.data.nodeExecutions").isArray());
    assertThat(engine.started.workflowName()).isEqualTo("CI-Failure-Triage");
    assertThat(engine.started.projectId()).isEqualTo("order");
    assertThat(engine.started.env()).isEqualTo("fat");
    assertThat(engine.started.async()).isFalse();
    assertThat(engine.started.varsJson()).contains("B-1001");
  }

  private static WorkflowRunDetail detail(
      String runId, String projectId, String env, WorkflowStatus status) {
    WorkflowRun run =
        new WorkflowRun(
            runId,
            "CI-Failure-Triage",
            1,
            projectId,
            env,
            "trc-web",
            status,
            null,
            "{}",
            null,
            null,
            null,
            null,
            0,
            0,
            0,
            0,
            STARTED,
            STARTED);
    return new WorkflowRunDetail(run, List.of());
  }

  private static final class ScopeFilter implements Filter {

    private final Principal principal;
    private final ProjectContext context;

    private ScopeFilter(Principal principal, ProjectContext context) {
      this.principal = principal;
      this.context = context;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {
      try (ProjectContextHolder.Scope ignored = ProjectContextHolder.open(context);
          PrincipalContext.Scope principalScope = PrincipalContext.open(principal)) {
        chain.doFilter(request, response);
      }
    }
  }

  private static final class FakeEngine implements WorkflowEngine {

    private WorkflowRunDetail stored;
    private WorkflowRunDetail resumed;
    private ProjectContext resumedScope;
    private RuntimeException getFailure;
    private RuntimeException registerFailure;
    private int gets;
    private WorkflowStartRequest started;

    @Override
    public WorkflowDefinition register(
        String projectId, String document, boolean checkAgentExists) {
      if (registerFailure != null) {
        throw registerFailure;
      }
      throw new UnsupportedOperationException("register");
    }

    @Override
    public List<WorkflowDefinition> listDefinitions(String projectId) {
      return List.of();
    }

    @Override
    public WorkflowRunDetail start(WorkflowStartRequest request) {
      this.started = request;
      return detail("wfr-ci", request.projectId(), request.env(), WorkflowStatus.SUCCEEDED);
    }

    @Override
    public WorkflowRunDetail getRun(String workflowRunId) {
      gets++;
      if (getFailure != null) {
        throw getFailure;
      }
      if (stored == null) {
        throw new WorkflowNotFoundException("运行不存在");
      }
      return stored;
    }

    @Override
    public List<WorkflowRun> listRuns(
        String projectId, String env, String status, String workflowName, int limit) {
      return List.of();
    }

    @Override
    public WorkflowRunDetail cancel(String workflowRunId) {
      throw new UnsupportedOperationException("cancel");
    }

    @Override
    public WorkflowRunDetail resume(String workflowRunId) {
      this.resumedScope = ProjectContextHolder.current();
      if (resumed == null) {
        throw new UnsupportedOperationException("resume");
      }
      return resumed;
    }
  }
}

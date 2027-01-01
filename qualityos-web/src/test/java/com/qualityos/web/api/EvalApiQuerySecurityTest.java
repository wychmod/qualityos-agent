package com.qualityos.web.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalEngine;
import com.qualityos.core.eval.EvalGateStatus;
import com.qualityos.core.eval.EvalNotFoundException;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.web.GlobalExceptionHandler;
import com.qualityos.web.project.ProjectContextFilter;
import com.qualityos.web.project.ProjectScopeProperties;
import com.qualityos.web.security.SecurityProperties;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** TC-Q10-01：评测集详情（含题目）与历史评测运行列表的正常查询与越权隔离。 */
class EvalApiQuerySecurityTest {

  private static final Instant BASE_TIME = Instant.parse("2027-01-02T00:00:00Z");
  private static final Principal DEMO_USER =
      new Principal(
          "demo-qa", PrincipalType.USER, Set.of(), Set.of(), Set.of("demo"), Set.of("fat"));
  private static final Principal OTHER_USER =
      new Principal(
          "other-qa", PrincipalType.USER, Set.of(), Set.of(), Set.of("payments"), Set.of("fat"));

  @Test
  @DisplayName("同项目可读取评测集详情（含题目）与按开始时间倒序的历史评测列表")
  void allowsSameProjectDatasetDetailAndRunList() throws Exception {
    StubEvalEngine engine = seededEngine();
    MockMvc mvc = mockMvc(engine, DEMO_USER);

    mvc.perform(
            get("/api/v1/eval/datasets/eds-demo")
                .header("X-Project-Id", "demo")
                .header("X-Env", "fat"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.dataset.datasetId").value("eds-demo"))
        .andExpect(jsonPath("$.data.cases.length()").value(1))
        .andExpect(jsonPath("$.data.cases[0].caseKey").value("login-lockout"));

    mvc.perform(
            get("/api/v1/eval/runs")
                .param("datasetId", "eds-demo")
                .param("limit", "10")
                .header("X-Project-Id", "demo")
                .header("X-Env", "fat"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data[0].evalRunId").value("evr-newer"))
        .andExpect(jsonPath("$.data[1].evalRunId").value("evr-older"));
  }

  @Test
  @DisplayName("跨项目读取评测集详情返回 403，未认证返回 401，不存在返回 404")
  void enforcesAuthCrossProjectAndNotFound() throws Exception {
    StubEvalEngine engine = seededEngine();

    MockMvc otherMvc = mockMvc(engine, OTHER_USER);
    otherMvc
        .perform(
            get("/api/v1/eval/datasets/eds-demo")
                .header("X-Project-Id", "payments")
                .header("X-Env", "fat"))
        .andExpect(status().isForbidden());

    otherMvc
        .perform(get("/api/v1/eval/runs").header("X-Project-Id", "demo").header("X-Env", "fat"))
        .andExpect(status().isForbidden());

    MockMvc unauthenticatedMvc = mockMvc(engine, null);
    unauthenticatedMvc.perform(get("/api/v1/eval/runs")).andExpect(status().isUnauthorized());

    MockMvc demoMvc = mockMvc(engine, DEMO_USER);
    demoMvc
        .perform(
            get("/api/v1/eval/datasets/eds-missing")
                .header("X-Project-Id", "demo")
                .header("X-Env", "fat"))
        .andExpect(status().isNotFound());
  }

  private static MockMvc mockMvc(EvalEngine engine, Principal principal) {
    SecurityProperties security = new SecurityProperties("enforced", List.of(), null, null);
    EvalApiController controller =
        new EvalApiController(engine, new DefaultAccessAuthorizer(true), security);
    Filter principalFilter =
        (request, response, chain) -> {
          if (principal == null) {
            chain.doFilter(request, response);
            return;
          }
          try (PrincipalContext.Scope ignored = PrincipalContext.open(principal)) {
            chain.doFilter(request, response);
          }
        };
    ProjectContextFilter projectFilter =
        new ProjectContextFilter(ProjectScopeProperties.defaults(), security, new ObjectMapper());
    return MockMvcBuilders.standaloneSetup(controller)
        .setControllerAdvice(new GlobalExceptionHandler())
        .addFilters(principalFilter, projectFilter)
        .build();
  }

  private static StubEvalEngine seededEngine() {
    StubEvalEngine engine = new StubEvalEngine();
    EvalDataset demoDataset =
        new EvalDataset(
            "eds-demo",
            "demo",
            "login-golden",
            "1.0",
            EvalTaskType.TEST_CASE_GEN,
            "登录黄金题库",
            BASE_TIME);
    EvalCase demoCase =
        new EvalCase(
            "ecs-1",
            "eds-demo",
            "login-lockout",
            "生成登录锁定用例",
            null,
            "qa.test_cases.v1",
            List.of("search_qa_knowledge"),
            List.of("send_notify"),
            List.of("15分钟"),
            "{\"criteria\":[{\"name\":\"coverage\",\"weight\":1.0}]}",
            null,
            null);
    engine.importDataset(demoDataset, List.of(demoCase));
    engine.addRun(
        new EvalRun(
            "evr-older",
            "eds-demo",
            "demo",
            "fat",
            "AGENT",
            "qa-case-author",
            null,
            EvalGateStatus.GATE_PASSED,
            List.of(),
            1,
            1,
            1.0,
            0.90,
            1200.0,
            0,
            BASE_TIME.plusSeconds(10),
            BASE_TIME.plusSeconds(20)));
    engine.addRun(
        new EvalRun(
            "evr-newer",
            "eds-demo",
            "demo",
            "fat",
            "AGENT",
            "qa-case-author",
            "evr-older",
            EvalGateStatus.GATE_PASSED,
            List.of(),
            1,
            1,
            1.0,
            0.95,
            1100.0,
            0,
            BASE_TIME.plusSeconds(60),
            BASE_TIME.plusSeconds(75)));
    return engine;
  }

  private static final class StubEvalEngine implements EvalEngine {
    private final Map<String, EvalDataset> datasets = new ConcurrentHashMap<>();
    private final Map<String, List<EvalCase>> cases = new ConcurrentHashMap<>();
    private final Map<String, EvalRun> runs = new ConcurrentHashMap<>();

    void addRun(EvalRun run) {
      runs.put(run.evalRunId(), run);
    }

    @Override
    public EvalDataset importDataset(EvalDataset dataset, List<EvalCase> evalCases) {
      datasets.put(dataset.datasetId(), dataset);
      cases.put(dataset.datasetId(), List.copyOf(evalCases));
      return dataset;
    }

    @Override
    public List<EvalDataset> listDatasets(String projectId) {
      return datasets.values().stream().filter(d -> d.projectId().equals(projectId)).toList();
    }

    @Override
    public EvalDataset getDataset(String datasetId) {
      EvalDataset found = datasets.get(datasetId);
      if (found == null) {
        throw new EvalNotFoundException("评测集不存在");
      }
      return found;
    }

    @Override
    public List<EvalCase> listCases(String datasetId) {
      getDataset(datasetId);
      return cases.getOrDefault(datasetId, List.of());
    }

    @Override
    public EvalRunDetail runEval(EvalStartRequest request) {
      throw new UnsupportedOperationException();
    }

    @Override
    public EvalRunDetail getRun(String evalRunId) {
      EvalRun found = runs.get(evalRunId);
      if (found == null) {
        throw new EvalNotFoundException("评测运行不存在");
      }
      return new EvalRunDetail(found, List.of());
    }

    @Override
    public List<EvalRun> listRuns(String projectId, String env, String datasetId, int limit) {
      return runs.values().stream()
          .filter(r -> r.projectId().equals(projectId) && r.env().equals(env))
          .filter(r -> datasetId == null || datasetId.isBlank() || r.datasetId().equals(datasetId))
          .sorted(Comparator.comparing(EvalRun::startedAt).reversed())
          .limit(limit)
          .toList();
    }
  }
}

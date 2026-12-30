package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseExecutor;
import com.qualityos.core.eval.EvalCaseScore;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalEngine;
import com.qualityos.core.eval.EvalGateStatus;
import com.qualityos.core.eval.EvalNotFoundException;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunAuditReader.LlmCallAuditRecord;
import com.qualityos.core.run.RunAuditReader.RunAuditSnapshot;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.eval.DeterministicEvalScorer;
import com.qualityos.eval.LlmJudgeEvalScorer;
import com.qualityos.eval.QaEvalEngineImpl;
import com.qualityos.web.GlobalExceptionHandler;
import com.qualityos.web.api.EvalApiController;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** D4 预算跳过、D11 expectedKeywords 评分，以及 D6/D10 控制器正常/404/400/403。 */
class QaEvalApiAndBudgetTest {

  private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");
  private static final Principal ALICE =
      new Principal(
          "alice", PrincipalType.USER, Set.of(), Set.of(), Set.of("order"), Set.of("fat"));
  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("D4：maxTotalTokens 命中后未开始的题目跳过，不再执行")
  void budgetSkipsNotStartedCases() {
    MemoryEvalStore store = new MemoryEvalStore();
    FixedAudit audit = new FixedAudit(15);
    AtomicInteger executed = new AtomicInteger();
    EvalCaseExecutor executor =
        request -> {
          executed.incrementAndGet();
          return new EvalCaseExecutor.EvalCaseExecution(request.childRunId(), "{}", 1L);
        };
    QaEvalEngineImpl engine =
        new QaEvalEngineImpl(
            store,
            store,
            new DeterministicEvalScorer(audit, null),
            new LlmJudgeEvalScorer(null, null),
            executor,
            1);
    EvalDataset dataset =
        engine.importDataset(
            new EvalDataset(null, "order", "budget", "1.0", EvalTaskType.RISK_GATE, null, NOW),
            List.of(
                new EvalCase(
                    null, null, "a", "p1", null, null, List.of(), List.of(), List.of(), null, null,
                    null),
                new EvalCase(
                    null, null, "b", "p2", null, null, List.of(), List.of(), List.of(), null, null,
                    null),
                new EvalCase(
                    null, null, "c", "p3", null, null, List.of(), List.of(), List.of(), null, null,
                    null)));

    EvalRunDetail detail =
        engine.runEval(
            new EvalStartRequest(
                "order", "fat", dataset.datasetId(), "AGENT", "qa", null, null, 10));

    assertThat(executed.get()).isEqualTo(1);
    assertThat(detail.results()).hasSize(3);
    assertThat(detail.results().stream().filter(result -> result.childRunId() == null).count())
        .isEqualTo(2);
    assertThat(detail.results())
        .filteredOn(result -> result.childRunId() == null)
        .allSatisfy(result -> assertThat(result.failureReasons()).contains("maxTotalTokens"));
    assertThat(detail.run().avgTokens()).isEqualTo(5.0);
  }

  @Test
  @DisplayName("D11：expectedKeywords 参与确定性评分")
  void expectedKeywordsAffectScore() {
    FixedAudit audit = new FixedAudit(5);
    DeterministicEvalScorer scorer = new DeterministicEvalScorer(audit, null);
    EvalCase evalCase =
        new EvalCase(
            "ecs1",
            "eds1",
            "kw",
            "p",
            null,
            null,
            List.of(),
            List.of(),
            List.of("必须出现"),
            null,
            null,
            null);

    EvalCaseScore missed = scorer.score(evalCase, "run-1", "无关内容", 1L);
    EvalCaseScore hit = scorer.score(evalCase, "run-2", "这里必须出现关键字", 1L);

    assertThat(missed.passed()).isFalse();
    assertThat(missed.failureReasons()).contains("expectedKeywords");
    assertThat(hit.passed()).isTrue();
  }

  @Test
  @DisplayName("D6/D10：控制器正常导入/启动/查询 200，未知 404，校验失败 400 五字段信封，越权基线 403")
  void controllerNormalAndErrors() throws Exception {
    MemoryEvalStore store = new MemoryEvalStore();
    FixedAudit audit = new FixedAudit(10);
    QaEvalEngineImpl real =
        new QaEvalEngineImpl(
            store,
            store,
            new DeterministicEvalScorer(audit, null),
            new LlmJudgeEvalScorer(null, null),
            request -> new EvalCaseExecutor.EvalCaseExecution(request.childRunId(), "必须出现", 1L),
            1);
    EvalApiController controller =
        new EvalApiController(
            new ForeignBaselineEngine(real),
            new DefaultAccessAuthorizer(false),
            new SecurityProperties("enforced", List.of(), null, null));
    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .addFilters(new ScopeFilter())
            .build();

    MvcResult imported =
        mvc.perform(
                post("/api/v1/eval/datasets")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"name\":\"api\",\"version\":\"1.0\",\"taskType\":\"TEST_CASE_GEN\","
                            + "\"cases\":[{\"caseKey\":\"k1\",\"prompt\":\"p1\","
                            + "\"expectedKeywords\":[\"必须出现\"]}]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andReturn();
    JsonNode dataset = mapper.readTree(imported.getResponse().getContentAsString()).path("data");
    String datasetId = dataset.path("datasetId").asText();
    assertThat(datasetId).startsWith("eds");

    MvcResult started =
        mvc.perform(
                post("/api/v1/eval/runs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"datasetId\":\""
                            + datasetId
                            + "\",\"targetType\":\"AGENT\",\"targetName\":\"qa\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.results[0].passed").value(true))
            .andExpect(jsonPath("$.data.run.projectId").value("order"))
            .andExpect(jsonPath("$.data.run.env").value("fat"))
            .andReturn();
    String evalRunId =
        mapper
            .readTree(started.getResponse().getContentAsString())
            .path("data")
            .path("run")
            .path("evalRunId")
            .asText();

    mvc.perform(get("/api/v1/eval/runs/" + evalRunId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.run.evalRunId").value(evalRunId));

    mvc.perform(get("/api/v1/eval/runs/evr-missing"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(404))
        .andExpect(jsonPath("$.traceId").hasJsonPath());

    for (String badImport :
        List.of(
            "{\"name\":\"api\",\"taskType\":\"TEST_CASE_GEN\",\"cases\":[{\"prompt\":\"p\"}]}",
            "{\"name\":\"api\",\"taskType\":\"TEST_CASE_GEN\",\"cases\":[{\"caseKey\":\"k\"}]}",
            "{\"name\":\"api\",\"taskType\":\"TEST_CASE_GEN\",\"cases\":[{\"caseKey\":\"k\",\"prompt\":\"p\"},{\"caseKey\":\"k\",\"prompt\":\"p2\"}]}",
            "{\"name\":\"api\",\"taskType\":\"UNKNOWN\"}")) {
      mvc.perform(
              post("/api/v1/eval/datasets")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(badImport))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400))
          .andExpect(jsonPath("$.message").isNotEmpty())
          .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()))
          .andExpect(jsonPath("$.timestamp").isNotEmpty())
          .andExpect(jsonPath("$.traceId").hasJsonPath());
    }
    for (String badStart :
        List.of(
            "{\"datasetId\":\"" + datasetId + "\",\"targetType\":\"BOGUS\",\"targetName\":\"qa\"}",
            "{\"datasetId\":\"" + datasetId + "\",\"targetType\":\"AGENT\",\"targetName\":\" \"}",
            "{\"datasetId\":\""
                + datasetId
                + "\",\"targetType\":\"AGENT\",\"targetName\":\"qa\",\"maxTotalTokens\":0}")) {
      mvc.perform(
              post("/api/v1/eval/runs").contentType(MediaType.APPLICATION_JSON).content(badStart))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value(400));
    }

    mvc.perform(
            post("/api/v1/eval/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"datasetId\":\""
                        + datasetId
                        + "\",\"targetType\":\"AGENT\",\"targetName\":\"qa\","
                        + "\"baselineEvalRunId\":\"evr-foreign\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));
  }

  private static final class ForeignBaselineEngine implements EvalEngine {
    private final EvalEngine delegate;

    private ForeignBaselineEngine(EvalEngine delegate) {
      this.delegate = delegate;
    }

    @Override
    public EvalDataset importDataset(EvalDataset dataset, List<EvalCase> cases) {
      return delegate.importDataset(dataset, cases);
    }

    @Override
    public List<EvalDataset> listDatasets(String projectId) {
      return delegate.listDatasets(projectId);
    }

    @Override
    public EvalDataset getDataset(String datasetId) {
      return delegate.getDataset(datasetId);
    }

    @Override
    public EvalRunDetail runEval(EvalStartRequest request) {
      return delegate.runEval(request);
    }

    @Override
    public EvalRunDetail getRun(String evalRunId) {
      if ("evr-foreign".equals(evalRunId)) {
        EvalRun foreign =
            new EvalRun(
                evalRunId,
                "eds-pay",
                "payment",
                "fat",
                "AGENT",
                "qa",
                null,
                EvalGateStatus.GATE_PASSED,
                List.of(),
                1,
                1,
                1.0,
                1.0,
                1.0,
                0,
                NOW,
                NOW);
        return new EvalRunDetail(foreign, List.of());
      }
      if ("evr-missing".equals(evalRunId)) {
        throw new EvalNotFoundException("评测运行不存在");
      }
      return delegate.getRun(evalRunId);
    }
  }

  private static final class FixedAudit implements RunAuditReader {
    private final int tokens;

    private FixedAudit(int tokens) {
      this.tokens = tokens;
    }

    @Override
    public RunAuditSnapshot readByRunId(String runId) {
      return new RunAuditSnapshot(
          runId,
          List.of(
              new LlmCallAuditRecord(
                  1L,
                  "eval",
                  runId,
                  true,
                  0,
                  "mock",
                  "mock",
                  new Usage(tokens - 5, 5, tokens),
                  "t",
                  true,
                  null,
                  1L,
                  NOW)),
          List.of());
    }
  }

  private static final class ScopeFilter implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {
      try (ProjectContextHolder.Scope ignored =
              ProjectContextHolder.open(new ProjectContext("order", "fat"));
          PrincipalContext.Scope principal = PrincipalContext.open(ALICE)) {
        chain.doFilter(request, response);
      }
    }
  }
}

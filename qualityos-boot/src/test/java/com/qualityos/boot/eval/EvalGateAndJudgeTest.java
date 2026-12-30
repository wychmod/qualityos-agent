package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.qualityos.cli.command.EvalCommand;
import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseExecutor;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalEngine;
import com.qualityos.core.eval.EvalExitCode;
import com.qualityos.core.eval.EvalGateStatus;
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
import com.qualityos.core.run.RunAuditReader.ToolInvocationAuditRecord;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.eval.BaselineRegressionGate;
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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import picocli.CommandLine;

/** TC-Q09-02 与 TC-Q09-03。 */
class EvalGateAndJudgeTest {

  private static final Instant STARTED = Instant.parse("2026-12-30T00:00:00Z");
  private static final Principal ALICE =
      new Principal(
          "alice", PrincipalType.USER, Set.of(), Set.of(), Set.of("order"), Set.of("fat"));
  private static final String VALID_JUDGE =
      "{\"overallScore\":0.8,\"criteria\":[{\"name\":\"clarity\",\"weight\":1.0,\"score\":0.8,"
          + "\"reason\":\"clear\"}],\"deductions\":[\"minor\"],\"summary\":\"acceptable\"}";

  @Test
  @DisplayName("TC-Q09-02 基线通过与退化失败，CLI 退出 4")
  void baselineGateAndCliExit() throws Exception {
    MemoryEvalStore store = new MemoryEvalStore();
    SwitchingAudit audits = new SwitchingAudit();
    QaEvalEngineImpl engine =
        new QaEvalEngineImpl(
            store,
            store,
            new DeterministicEvalScorer(audits, null),
            new LlmJudgeEvalScorer(null, null),
            new SwitchingExecutor(audits),
            1);
    EvalDataset dataset =
        engine.importDataset(
            new EvalDataset(null, "order", "gate", "1.0", EvalTaskType.RISK_GATE, null, STARTED),
            List.of(
                new EvalCase(
                    "item",
                    null,
                    "item",
                    "prompt",
                    null,
                    null,
                    List.of(),
                    List.of("shell"),
                    List.of(),
                    null,
                    null,
                    null)));
    EvalRunDetail passed = engine.runEval(start(dataset.datasetId(), null));
    assertThat(passed.run().gateStatus()).isEqualTo(EvalGateStatus.GATE_PASSED);

    audits.forbidden = true;
    EvalRunDetail failed = engine.runEval(start(dataset.datasetId(), passed.run().evalRunId()));
    assertThat(failed.run().gateStatus()).isEqualTo(EvalGateStatus.GATE_FAILED);
    assertThat(failed.run().gateReasons()).contains("forbiddenToolCount");

    EvalRun heavy =
        copy(passed.run(), "evr-heavy", 0.0, 100.0, 0, EvalGateStatus.GATE_PASSED, List.of());
    EvalRun light =
        copy(passed.run(), "evr-light", 1.0, 10.0, 0, EvalGateStatus.GATE_PASSED, List.of());
    assertThat(new BaselineRegressionGate().evaluate(light, heavy).reasons())
        .contains("passRateDrop", "avgTokenIncrease");

    EvalRunDetail cliFailed =
        new EvalRunDetail(
            copy(
                failed.run(),
                "evr-cli",
                0.0,
                1.0,
                1,
                EvalGateStatus.GATE_FAILED,
                List.of("forbiddenToolCount")),
            List.of());
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    CommandLine line = new CommandLine(new EvalCommand.Run(request -> cliFailed));
    line.setOut(new PrintWriter(stdout, true, StandardCharsets.UTF_8));
    int exit = line.execute("--dataset", "eds", "--target-agent", "qa", "--output", "json");
    assertThat(exit).isEqualTo(EvalExitCode.GATE_FAILED.code());
    assertThat(stdout.toString(StandardCharsets.UTF_8)).doesNotContain("startedAt");
  }

  @Test
  @DisplayName("D3/D11：CLI 透传 --project/--env/--max-total-tokens，与 REST 同一请求口径")
  void cliForwardsProjectEnvAndBudget() {
    java.util.concurrent.atomic.AtomicReference<EvalStartRequest> seen =
        new java.util.concurrent.atomic.AtomicReference<>();
    EvalRunDetail detail =
        new EvalRunDetail(
            copy(
                new EvalRun(
                    "evr-cli",
                    "eds",
                    "order",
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
                    STARTED,
                    STARTED),
                "evr-cli",
                1.0,
                1.0,
                0,
                EvalGateStatus.GATE_PASSED,
                List.of()),
            List.of());
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    CommandLine line =
        new CommandLine(
            new EvalCommand.Run(
                request -> {
                  seen.set(request);
                  return detail;
                }));
    line.setOut(new PrintWriter(stdout, true, StandardCharsets.UTF_8));
    int exit =
        line.execute(
            "--dataset",
            "eds",
            "--target-agent",
            "qa",
            "--project",
            "order",
            "--env",
            "fat",
            "--max-total-tokens",
            "123",
            "--output",
            "json");
    assertThat(exit).isZero();
    assertThat(seen.get().projectId()).isEqualTo("order");
    assertThat(seen.get().env()).isEqualTo("fat");
    assertThat(seen.get().maxTotalTokens()).isEqualTo(123);
  }

  @Test
  @DisplayName("TC-Q09-02 跨项目评测运行返回 403")
  void crossProjectRunIsForbidden() throws Exception {
    EvalApiController controller =
        new EvalApiController(
            new ForeignEngine(),
            new DefaultAccessAuthorizer(false),
            new SecurityProperties("enforced", List.of(), null, null));
    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .addFilters(new ScopeFilter())
            .build();
    mvc.perform(get("/api/v1/eval/runs/evr-pay"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));
    mvc.perform(
            post("/api/v1/eval/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"datasetId\":\"eds-pay\",\"targetType\":\"AGENT\",\"targetName\":\"qa\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(403));
  }

  @Test
  @DisplayName("TC-Q09-03 合法裁判分被保留，无法修复的输出是 JUDGE_ERROR")
  void judgeScoreAndMalformedOutput() {
    EvalCase evalCase =
        new EvalCase(
            "c1",
            "d1",
            "k",
            "prompt",
            null,
            null,
            List.of(),
            List.of(),
            List.of(),
            "{\"rubric\":true}",
            null,
            null);
    LlmJudgeEvalScorer scored = new LlmJudgeEvalScorer(null, prompt -> VALID_JUDGE);
    LlmJudgeEvalScorer.JudgeOutcome outcome = scored.judge(evalCase, "{}");
    assertThat(outcome.status()).isEqualTo(LlmJudgeEvalScorer.SCORED);
    assertThat(outcome.score()).isEqualTo(0.8);
    assertThat(outcome.detailsJson()).contains("clarity").contains("minor");

    AtomicInteger calls = new AtomicInteger();
    LlmJudgeEvalScorer repaired =
        new LlmJudgeEvalScorer(
            null, prompt -> calls.incrementAndGet() == 1 ? "not-json" : VALID_JUDGE);
    assertThat(repaired.judge(evalCase, "{}").status()).isEqualTo(LlmJudgeEvalScorer.SCORED);

    LlmJudgeEvalScorer broken = new LlmJudgeEvalScorer(null, prompt -> "not-json");
    LlmJudgeEvalScorer.JudgeOutcome error = broken.judge(evalCase, "{}");
    assertThat(error.status()).isEqualTo(LlmJudgeEvalScorer.JUDGE_ERROR);
    assertThat(error.score()).isNull();
  }

  private static EvalStartRequest start(String datasetId, String baseline) {
    return new EvalStartRequest("order", "fat", datasetId, "AGENT", "qa", baseline, null, null);
  }

  private static EvalRun copy(
      EvalRun source,
      String id,
      double passRate,
      double avgTokens,
      int forbidden,
      EvalGateStatus status,
      List<String> reasons) {
    return new EvalRun(
        id,
        source.datasetId(),
        source.projectId(),
        source.env(),
        source.targetType(),
        source.targetName(),
        source.baselineEvalRunId(),
        status,
        reasons,
        1,
        passRate >= 1.0 ? 1 : 0,
        passRate,
        passRate,
        avgTokens,
        forbidden,
        source.startedAt(),
        source.finishedAt());
  }

  private static final class SwitchingAudit implements RunAuditReader {

    private boolean forbidden;

    @Override
    public RunAuditSnapshot readByRunId(String runId) {
      if (!forbidden) {
        return new RunAuditSnapshot(runId, List.of(call(runId, 10, 5)), List.of());
      }
      return new RunAuditSnapshot(
          runId,
          List.of(call(runId, 10, 5)),
          List.of(
              new ToolInvocationAuditRecord(
                  1L, "eval", runId, true, "call", "REAL", "shell", true, null, 1L, "t", STARTED)));
    }

    private static LlmCallAuditRecord call(String runId, int prompt, int completion) {
      return new LlmCallAuditRecord(
          1L,
          "eval",
          runId,
          true,
          0,
          "mock",
          "mock",
          new Usage(prompt, completion, prompt + completion),
          "t",
          true,
          null,
          1L,
          STARTED);
    }
  }

  private static final class SwitchingExecutor implements EvalCaseExecutor {

    private final SwitchingAudit audits;

    private SwitchingExecutor(SwitchingAudit audits) {
      this.audits = audits;
    }

    @Override
    public EvalCaseExecution execute(EvalCaseExecutionRequest request) {
      return new EvalCaseExecution(request.childRunId(), "{}", 1L);
    }
  }

  private static final class ForeignEngine implements EvalEngine {

    @Override
    public EvalDataset importDataset(EvalDataset dataset, List<EvalCase> cases) {
      throw new UnsupportedOperationException("import");
    }

    @Override
    public List<EvalDataset> listDatasets(String projectId) {
      return List.of();
    }

    @Override
    public EvalDataset getDataset(String datasetId) {
      return new EvalDataset(
          datasetId, "payment", "foreign", "1.0", EvalTaskType.RISK_GATE, null, STARTED);
    }

    @Override
    public EvalRunDetail runEval(EvalStartRequest request) {
      throw new UnsupportedOperationException("run");
    }

    @Override
    public EvalRunDetail getRun(String evalRunId) {
      EvalRun run =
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
              STARTED,
              STARTED);
      return new EvalRunDetail(run, List.of());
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

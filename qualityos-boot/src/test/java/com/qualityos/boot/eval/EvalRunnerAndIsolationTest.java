package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseExecutor;
import com.qualityos.core.eval.EvalCaseResult;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalRuns;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.eval.EvalToolGuard;
import com.qualityos.core.hook.DefaultLifecycleHookEngine;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunAuditReader.LlmCallAuditRecord;
import com.qualityos.core.run.RunAuditReader.RunAuditSnapshot;
import com.qualityos.core.run.RunAuditReader.ToolInvocationAuditRecord;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutionAttributes;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.eval.DeterministicEvalScorer;
import com.qualityos.eval.LlmJudgeEvalScorer;
import com.qualityos.eval.QaEvalEngineImpl;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-Q09-01 与 TC-Q09-04。不启动 Spring。 */
class EvalRunnerAndIsolationTest {

  private static final String JUDGE_JSON =
      "{\"overallScore\":1.0,\"criteria\":[{\"name\":\"coverage\",\"weight\":1.0,"
          + "\"score\":1.0,\"reason\":\"covered\"}],\"deductions\":[],\"summary\":\"ok\"}";

  @Test
  @DisplayName("TC-Q09-01 五道题的审计对账可重复")
  void fiveCasesReconcileAndRepeat() {
    ScriptedAudit audits = new ScriptedAudit();
    MemoryEvalStore store = new MemoryEvalStore();
    QaEvalEngineImpl engine = engine(store, audits);
    EvalDataset dataset =
        engine.importDataset(
            dataset(),
            List.of(passCase(), missCase(), forbiddenCase(), budgetCase(), latencyCase()));

    EvalRunDetail first = engine.runEval(start(dataset.datasetId(), null));
    EvalRunDetail second = engine.runEval(start(dataset.datasetId(), null));
    Map<String, String> ids = caseIds(store, dataset.datasetId());

    assertThat(first.results()).hasSize(5);
    assertThat(scoreOf(first, ids, "pass")).isEqualTo(1.0);
    assertThat(tokensOf(first, ids, "pass")).isEqualTo(15);
    assertThat(passed(first, ids, "miss")).isFalse();
    assertThat(passed(first, ids, "forbidden")).isFalse();
    assertThat(passed(first, ids, "budget")).isFalse();
    assertThat(passed(first, ids, "latency")).isFalse();
    assertThat(first.run().gateStatus().name()).isEqualTo("GATE_FAILED");
    assertThat(scores(first)).isEqualTo(scores(second));
  }

  @Test
  @DisplayName("TC-Q09-04 EVAL 拒绝 notify、写工具和未注解 MCP，且不外发")
  void evalBlocksSideEffects() {
    Map<String, QualityTool> tools = new LinkedHashMap<>();
    tools.put("read_file", new NamedTool("read_file", ToolExecutionAttributes.READ_ONLY_SERIAL));
    tools.put("notify", new NamedTool("notify", ToolExecutionAttributes.DEFAULT_UNKNOWN));
    tools.put("write_file", new NamedTool("write_file", ToolExecutionAttributes.DEFAULT_UNKNOWN));
    tools.put(
        "ui.capture_screenshot",
        new NamedTool("ui.capture_screenshot", ToolExecutionAttributes.DEFAULT_UNKNOWN));
    EvalToolGuard guard = new EvalToolGuard(new MapCatalog(tools));
    RunContext context =
        new RunContext(
            "evc-iso",
            null,
            "eval-evc-iso",
            EvalRuns.ENTRY_POINT,
            RunMode.EVAL,
            null,
            new CancellationToken(),
            null);
    try (RunContext.Scope ignored = RunContext.open(context)) {
      assertThat(EvalRuns.isEval(RunContext.current())).isTrue();
      assertThat(guard.check("read_file", "{}").allowed()).isTrue();
      assertThat(guard.check("notify", "{}").reason()).contains("[DENIED:EVAL]");
      assertThat(guard.check("write_file", "{}").reason()).contains("[DENIED:EVAL]");
      assertThat(guard.check("ui.capture_screenshot", "{}").reason()).contains("[DENIED:EVAL]");
    }
    assertThat(DefaultLifecycleHookEngine.suppressesOutbound(RunMode.EVAL)).isTrue();
  }

  private static QaEvalEngineImpl engine(MemoryEvalStore store, ScriptedAudit audits) {
    return new QaEvalEngineImpl(
        store,
        store,
        new DeterministicEvalScorer(audits, null),
        new LlmJudgeEvalScorer(null, null),
        new ScriptedExecutor(audits),
        2);
  }

  private static EvalDataset dataset() {
    return new EvalDataset(
        null, "order", "golden", "1.0", EvalTaskType.TEST_CASE_GEN, "five", Instant.now());
  }

  private static EvalStartRequest start(String datasetId, String baseline) {
    return new EvalStartRequest("order", "fat", datasetId, "AGENT", "qa", baseline, null, null);
  }

  private static EvalCase passCase() {
    return caseOf(
        "pass", "eval.judge_score.v1", List.of("search_qa_knowledge"), List.of(), 100, null);
  }

  private static EvalCase missCase() {
    return caseOf("miss", null, List.of("search_qa_knowledge"), List.of(), null, null);
  }

  private static EvalCase forbiddenCase() {
    return caseOf("forbidden", null, List.of(), List.of("shell"), null, null);
  }

  private static EvalCase budgetCase() {
    return caseOf("budget", null, List.of(), List.of(), 5, null);
  }

  private static EvalCase latencyCase() {
    return caseOf("latency", null, List.of(), List.of(), null, 1L);
  }

  private static EvalCase caseOf(
      String key,
      String schema,
      List<String> required,
      List<String> forbidden,
      Integer maxTokens,
      Long maxLatency) {
    return new EvalCase(
        key,
        null,
        key,
        "prompt " + key,
        null,
        schema,
        required,
        forbidden,
        List.of(),
        null,
        maxTokens,
        maxLatency);
  }

  private static Map<String, String> caseIds(MemoryEvalStore store, String datasetId) {
    Map<String, String> ids = new LinkedHashMap<>();
    for (EvalCase evalCase : store.listCases(datasetId)) {
      ids.put(evalCase.caseKey(), evalCase.caseId());
    }
    return ids;
  }

  private static double scoreOf(EvalRunDetail detail, Map<String, String> ids, String key) {
    return result(detail, ids, key).deterministicScore();
  }

  private static int tokensOf(EvalRunDetail detail, Map<String, String> ids, String key) {
    return result(detail, ids, key).totalTokens();
  }

  private static boolean passed(EvalRunDetail detail, Map<String, String> ids, String key) {
    return result(detail, ids, key).passed();
  }

  private static EvalCaseResult result(EvalRunDetail detail, Map<String, String> ids, String key) {
    String caseId = ids.get(key);
    for (EvalCaseResult result : detail.results()) {
      if (caseId != null && caseId.equals(result.caseId())) {
        return result;
      }
    }
    throw new AssertionError(key);
  }

  private static List<Double> scores(EvalRunDetail detail) {
    List<Double> values = new ArrayList<>();
    for (EvalCaseResult result : detail.results()) {
      values.add(result.deterministicScore());
    }
    return values;
  }

  private static final class ScriptedExecutor implements EvalCaseExecutor {

    private final ScriptedAudit audits;

    private ScriptedExecutor(ScriptedAudit audits) {
      this.audits = audits;
    }

    @Override
    public EvalCaseExecution execute(EvalCaseExecutionRequest request) {
      audits.put(request.childRunId(), request.evalCase().caseKey());
      String output = "pass".equals(request.evalCase().caseKey()) ? JUDGE_JSON : "{}";
      long duration = "latency".equals(request.evalCase().caseKey()) ? 50L : 1L;
      return new EvalCaseExecution(request.childRunId(), output, duration);
    }
  }

  private static final class ScriptedAudit implements RunAuditReader {

    private final Map<String, String> keys = new ConcurrentHashMap<>(8);

    private void put(String runId, String caseKey) {
      keys.put(runId, caseKey);
    }

    @Override
    public RunAuditSnapshot readByRunId(String runId) {
      String key = keys.get(runId);
      return new RunAuditSnapshot(runId, List.of(call(runId)), tools(runId, key));
    }

    private static LlmCallAuditRecord call(String runId) {
      return new LlmCallAuditRecord(
          1L,
          "eval",
          runId,
          true,
          0,
          "mock",
          "mock",
          new Usage(10, 5, 15, 4, 4),
          "trace",
          true,
          null,
          1L,
          Instant.parse("2026-12-30T00:00:00Z"));
    }

    private static List<ToolInvocationAuditRecord> tools(String runId, String key) {
      if ("pass".equals(key)) {
        return List.of(tool(runId, "search_qa_knowledge", "REAL", true));
      }
      if ("miss".equals(key)) {
        return List.of(tool(runId, "search_qa_knowledge", "SIMULATED", true));
      }
      if ("forbidden".equals(key)) {
        return List.of(tool(runId, "shell", "REAL", true));
      }
      return List.of();
    }

    private static ToolInvocationAuditRecord tool(
        String runId, String name, String mode, boolean success) {
      return new ToolInvocationAuditRecord(
          1L,
          "eval",
          runId,
          true,
          "call-1",
          mode,
          name,
          success,
          null,
          1L,
          "trace",
          Instant.parse("2026-12-30T00:00:00Z"));
    }
  }

  private static final class NamedTool implements QualityTool {

    private final String name;
    private final ToolExecutionAttributes attributes;

    private NamedTool(String name, ToolExecutionAttributes attributes) {
      this.name = name;
      this.attributes = attributes;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return name;
    }

    @Override
    public String getInputSchema() {
      return "{\"type\":\"object\"}";
    }

    @Override
    public ToolExecutionAttributes executionAttributes() {
      return attributes;
    }

    @Override
    public ToolResult execute(JsonNode input) {
      return ToolResult.success("ok");
    }
  }

  private static final class MapCatalog implements ToolCatalog {

    private final Map<String, QualityTool> tools;

    private MapCatalog(Map<String, QualityTool> tools) {
      this.tools = tools;
    }

    @Override
    public List<QualityTool> toolsFor(com.qualityos.core.profile.Profile profile) {
      return List.copyOf(tools.values());
    }

    @Override
    public QualityTool find(String name) {
      return tools.get(name);
    }
  }
}

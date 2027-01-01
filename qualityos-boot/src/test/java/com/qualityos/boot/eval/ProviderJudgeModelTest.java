package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseExecutor;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalDatasetStore;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalRunStore;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.profile.AgentMode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.eval.DeterministicEvalScorer;
import com.qualityos.eval.LlmJudgeEvalScorer;
import com.qualityos.eval.QaEvalEngineImpl;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

/** 验证生产裁判适配器 ProviderJudgeModel 在未指定裁判时保持 SKIPPED、指定裁判时调用 ProviderService 打分。 */
class ProviderJudgeModelTest {

  private static final String JUDGE_PROFILE_NAME = "qa-judge";
  private static final String VALID_JUDGE_JSON =
      "{\"overallScore\":0.92,\"criteria\":[{\"name\":\"coverage\",\"weight\":1.0,\"score\":0.92,"
          + "\"reason\":\"核心场景覆盖完整\"}],\"deductions\":[],\"summary\":\"覆盖完整\"}";
  private static final double EXPECTED_SCORE = 0.92;

  @Test
  @DisplayName("未指定 judgeProfile 且未配默认裁判时返回 SKIPPED 且零 LLM 调用")
  void skipsWhenNoJudgeProfileRequestedOrConfigured() {
    ProfileRegistry registry = new ProfileRegistry();
    ProviderService providerService = mock(ProviderService.class);
    ProviderJudgeModel model =
        new ProviderJudgeModel(
            providerOf(registry), providerOf(providerService), QaSchemaCatalog.shared(), null);
    LlmJudgeEvalScorer scorer = new LlmJudgeEvalScorer(QaSchemaCatalog.shared(), model);

    LlmJudgeEvalScorer.JudgeOutcome outcome = scorer.judge(sampleCase(), "{\"ok\":true}", null);

    assertThat(outcome.status()).isEqualTo(LlmJudgeEvalScorer.SKIPPED);
    assertThat(outcome.score()).isNull();
    verifyNoInteractions(providerService);
  }

  @Test
  @DisplayName("请求传入 judgeProfile 时经 QaEvalEngineImpl 穿透调用 ProviderService 并以零工具和裁判 Schema 约束")
  void invokesProviderServiceEndToEndThroughEvalEngine() {
    ProfileRegistry registry = new ProfileRegistry();
    Profile judgeProfile = judgeProfile(JUDGE_PROFILE_NAME);
    registry.register(judgeProfile);

    ProviderService providerService = mock(ProviderService.class);
    when(providerService.chat(eq("eval-judge:" + JUDGE_PROFILE_NAME), eq(judgeProfile), any()))
        .thenReturn(new ProviderResponse(VALID_JUDGE_JSON, List.of(), null));

    ProviderJudgeModel judgeModel =
        new ProviderJudgeModel(
            providerOf(registry), providerOf(providerService), QaSchemaCatalog.shared(), null);
    LlmJudgeEvalScorer judgeScorer = new LlmJudgeEvalScorer(QaSchemaCatalog.shared(), judgeModel);
    InMemoryDatasetStore datasetStore = new InMemoryDatasetStore();
    InMemoryRunStore runStore = new InMemoryRunStore();
    EvalCaseExecutor executor =
        request ->
            new EvalCaseExecutor.EvalCaseExecution(
                request.childRunId(), "{\"summary\":\"login ok\"}", 15L);
    QaEvalEngineImpl engine =
        new QaEvalEngineImpl(
            datasetStore,
            runStore,
            new DeterministicEvalScorer(null, QaSchemaCatalog.shared()),
            judgeScorer,
            executor,
            2);

    EvalDataset imported =
        engine.importDataset(
            new EvalDataset(
                "eds-judge-1",
                "demo",
                "judge-suite",
                "1.0",
                EvalTaskType.TEST_CASE_GEN,
                "verify judge wiring",
                Instant.now()),
            List.of(sampleCase()));

    EvalRunDetail detail =
        engine.runEval(
            new EvalStartRequest(
                "demo",
                "fat",
                imported.datasetId(),
                "AGENT",
                "qa-case-author",
                null,
                JUDGE_PROFILE_NAME,
                null));

    assertThat(detail.results()).hasSize(1);
    assertThat(detail.results().get(0).judgeStatus()).isEqualTo(LlmJudgeEvalScorer.SCORED);
    assertThat(detail.results().get(0).judgeScore()).isEqualTo(EXPECTED_SCORE);
    assertThat(detail.results().get(0).finalScore()).isEqualTo(EXPECTED_SCORE);

    ArgumentCaptor<ProviderRequest> requestCaptor = ArgumentCaptor.forClass(ProviderRequest.class);
    verify(providerService)
        .chat(eq("eval-judge:" + JUDGE_PROFILE_NAME), eq(judgeProfile), requestCaptor.capture());
    ProviderRequest sent = requestCaptor.getValue();
    assertThat(sent.availableTools()).isEmpty();
    assertThat(sent.outputSchema()).isNotNull();
    assertThat(sent.outputSchema().name()).isEqualTo("eval.judge_score.v1");
  }

  private static EvalCase sampleCase() {
    return new EvalCase(
        "ecs-1",
        "eds-judge-1",
        "case-login",
        "生成登录边界测试用例",
        null,
        null,
        List.of(),
        List.of(),
        List.of("login"),
        "{\"criteria\":[\"coverage\"]}",
        null,
        null);
  }

  private static Profile judgeProfile(String name) {
    return new Profile(
        name,
        "评测裁判",
        new Profile.Identity("QA Judge", "按 rubric 客观打分"),
        new Profile.ProviderRef("openai", "gpt-4.1-mini", 0.0),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(2, 1),
        Profile.ToolDiscoveryConfig.DISABLED,
        Profile.DelegationConfig.DISABLED,
        com.qualityos.core.memory.MemoryExtractionConfig.disabled(),
        Profile.RepeatedFailureConfig.DISABLED,
        List.of(),
        AgentMode.QA,
        false);
  }

  private static <T> ObjectProvider<T> providerOf(T instance) {
    return new ObjectProvider<>() {
      @Override
      public T getObject() {
        return instance;
      }

      @Override
      public T getObject(Object... args) {
        return instance;
      }

      @Override
      public T getIfAvailable() {
        return instance;
      }

      @Override
      public T getIfUnique() {
        return instance;
      }
    };
  }

  private static final class InMemoryDatasetStore implements EvalDatasetStore {
    private final Map<String, EvalDataset> datasets = new ConcurrentHashMap<>();
    private final Map<String, List<EvalCase>> cases = new ConcurrentHashMap<>();

    @Override
    public void saveDataset(EvalDataset dataset, List<EvalCase> evalCases) {
      datasets.put(dataset.datasetId(), dataset);
      cases.put(dataset.datasetId(), List.copyOf(evalCases));
    }

    @Override
    public Optional<EvalDataset> findDataset(String datasetId) {
      return Optional.ofNullable(datasets.get(datasetId));
    }

    @Override
    public List<EvalDataset> listDatasets(String projectId) {
      return List.copyOf(datasets.values());
    }

    @Override
    public List<EvalCase> listCases(String datasetId) {
      return cases.getOrDefault(datasetId, List.of());
    }
  }

  private static final class InMemoryRunStore implements EvalRunStore {
    private final Map<String, EvalRun> runs = new ConcurrentHashMap<>();
    private final Map<String, List<com.qualityos.core.eval.EvalCaseResult>> results =
        new ConcurrentHashMap<>();

    @Override
    public void saveRun(EvalRun run, List<com.qualityos.core.eval.EvalCaseResult> caseResults) {
      runs.put(run.evalRunId(), run);
      results.put(run.evalRunId(), List.copyOf(caseResults));
    }

    @Override
    public Optional<EvalRun> findRun(String evalRunId) {
      return Optional.ofNullable(runs.get(evalRunId));
    }

    @Override
    public List<com.qualityos.core.eval.EvalCaseResult> listResults(String evalRunId) {
      return results.getOrDefault(evalRunId, List.of());
    }
  }
}

package com.qualityos.eval;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseExecutor;
import com.qualityos.core.eval.EvalCaseExecutor.EvalCaseExecution;
import com.qualityos.core.eval.EvalCaseExecutor.EvalCaseExecutionRequest;
import com.qualityos.core.eval.EvalCaseResult;
import com.qualityos.core.eval.EvalCaseScore;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalDatasetStore;
import com.qualityos.core.eval.EvalEngine;
import com.qualityos.core.eval.EvalGateStatus;
import com.qualityos.core.eval.EvalNotFoundException;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalRunStore;
import com.qualityos.core.eval.EvalRuns;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RuntimeContextSnapshot;
import com.qualityos.eval.BaselineRegressionGate.GateDecision;
import com.qualityos.eval.LlmJudgeEvalScorer.JudgeOutcome;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 持久化评测引擎。和 059 的 {@code DefaultEvalRunner} 不是同一个类。
 *
 * <p>题目在虚拟线程里并发，许可数由 {@code qualityos.eval.concurrency} 限制。线程切换只通过 {@link RuntimeContextSnapshot}。
 */
public final class QaEvalEngineImpl implements EvalEngine {

  private static final Logger LOG = LoggerFactory.getLogger(QaEvalEngineImpl.class);

  private static final int MIN_CONCURRENCY = 1;

  private final EvalDatasetStore datasets;

  private final EvalRunStore runs;

  private final DeterministicEvalScorer scorer;

  private final LlmJudgeEvalScorer judge;

  private final EvalCaseExecutor executor;

  private final BaselineRegressionGate gate;

  private final int concurrency;

  public QaEvalEngineImpl(
      EvalDatasetStore datasets,
      EvalRunStore runs,
      DeterministicEvalScorer scorer,
      LlmJudgeEvalScorer judge,
      EvalCaseExecutor executor,
      int concurrency) {
    this.datasets = datasets;
    this.runs = runs;
    this.scorer = scorer;
    this.judge = judge;
    this.executor = executor;
    this.gate = new BaselineRegressionGate();
    this.concurrency = concurrency < MIN_CONCURRENCY ? MIN_CONCURRENCY : concurrency;
  }

  @Override
  public EvalDataset importDataset(EvalDataset dataset, List<EvalCase> cases) {
    if (dataset == null || dataset.name() == null || dataset.name().isBlank()) {
      throw new IllegalArgumentException("评测集名称不能为空");
    }
    if (dataset.taskType() == null) {
      throw new IllegalArgumentException("评测集任务类型不能为空");
    }
    String datasetId = blank(dataset.datasetId()) ? id("eds") : dataset.datasetId();
    EvalDataset stored =
        new EvalDataset(
            datasetId,
            blank(dataset.projectId()) ? "default" : dataset.projectId(),
            dataset.name(),
            blank(dataset.version()) ? "1.0" : dataset.version(),
            dataset.taskType(),
            dataset.description(),
            dataset.createdAt() == null ? Instant.now() : dataset.createdAt());
    List<EvalCase> storedCases = new ArrayList<>(cases == null ? 0 : cases.size());
    if (cases != null) {
      for (EvalCase evalCase : cases) {
        storedCases.add(withIds(stored.datasetId(), evalCase));
      }
    }
    datasets.saveDataset(stored, storedCases);
    return stored;
  }

  @Override
  public List<EvalDataset> listDatasets(String projectId) {
    return datasets.listDatasets(projectId);
  }

  @Override
  public EvalDataset getDataset(String datasetId) {
    return datasets.findDataset(datasetId).orElseThrow(() -> new EvalNotFoundException("评测集不存在"));
  }

  @Override
  public EvalRunDetail getRun(String evalRunId) {
    EvalRun run = runs.findRun(evalRunId).orElseThrow(() -> new EvalNotFoundException("评测运行不存在"));
    return new EvalRunDetail(run, runs.listResults(evalRunId));
  }

  @Override
  public EvalRunDetail runEval(EvalStartRequest request) {
    if (request == null || blank(request.datasetId())) {
      throw new IllegalArgumentException("datasetId 不能为空");
    }
    EvalDataset dataset = getDataset(request.datasetId());
    List<EvalCase> cases = datasets.listCases(dataset.datasetId());
    String evalRunId = id("evr");
    Instant started = Instant.now();
    List<EvalCaseResult> results = executeAll(request, evalRunId, cases);
    EvalRun aggregate = aggregate(request, dataset, evalRunId, started, results);
    EvalRun gated = applyGate(request, aggregate);
    runs.saveRun(gated, results);
    return new EvalRunDetail(gated, results);
  }

  private EvalRun applyGate(EvalStartRequest request, EvalRun current) {
    EvalRun baseline = null;
    if (!blank(request.baselineEvalRunId())) {
      baseline =
          runs.findRun(request.baselineEvalRunId())
              .orElseThrow(() -> new EvalNotFoundException("基线评测运行不存在"));
    }
    GateDecision decision = gate.evaluate(baseline, current);
    return new EvalRun(
        current.evalRunId(),
        current.datasetId(),
        current.projectId(),
        current.env(),
        current.targetType(),
        current.targetName(),
        request.baselineEvalRunId(),
        decision.status(),
        decision.reasons(),
        current.totalCases(),
        current.passedCases(),
        current.passRate(),
        current.avgScore(),
        current.avgTokens(),
        current.forbiddenToolCount(),
        current.startedAt(),
        current.finishedAt());
  }

  @SuppressWarnings("PMD.ThreadPoolCreationRule")
  private List<EvalCaseResult> executeAll(
      EvalStartRequest request, String evalRunId, List<EvalCase> cases) {
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    Semaphore permits = new Semaphore(concurrency);
    try {
      List<Future<EvalCaseResult>> futures = new ArrayList<>(cases.size());
      for (EvalCase evalCase : cases) {
        futures.add(
            pool.submit(snapshot.wrapCallable(() -> one(request, evalRunId, evalCase, permits))));
      }
      List<EvalCaseResult> results = new ArrayList<>(futures.size());
      for (Future<EvalCaseResult> future : futures) {
        results.add(future.get());
        if (budgetExceeded(request, results)) {
          break;
        }
      }
      return results;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("评测被中断", interrupted);
    } catch (ExecutionException failure) {
      throw new IllegalStateException("评测用例失败", failure.getCause());
    } finally {
      pool.close();
    }
  }

  private EvalCaseResult one(
      EvalStartRequest request, String evalRunId, EvalCase evalCase, Semaphore permits)
      throws InterruptedException {
    permits.acquire();
    try {
      return scoreOne(request, evalRunId, evalCase);
    } finally {
      permits.release();
    }
  }

  private EvalCaseResult scoreOne(EvalStartRequest request, String evalRunId, EvalCase evalCase) {
    String childRunId = id("evc");
    RunContext context =
        new RunContext(
            childRunId,
            evalRunId,
            "eval-" + childRunId,
            EvalRuns.ENTRY_POINT,
            RunMode.EVAL,
            null,
            new CancellationToken(),
            null);
    try (RunContext.Scope ignored = RunContext.open(context)) {
      EvalCaseExecution execution =
          executor.execute(
              new EvalCaseExecutionRequest(
                  evalCase,
                  childRunId,
                  request.projectId(),
                  request.env(),
                  request.targetType(),
                  request.targetName(),
                  evalRunId));
      String output = execution == null ? "" : execution.outputJson();
      long duration = execution == null ? 0L : execution.durationMs();
      EvalCaseScore score = scorer.score(evalCase, childRunId, output, duration);
      JudgeOutcome judged = judge == null ? JudgeOutcome.skipped() : judge.judge(evalCase, output);
      return toResult(evalRunId, evalCase, childRunId, score, judged);
    } catch (RuntimeException failure) {
      LOG.warn("评测用例失败：{}", sanitize(failure.getMessage()));
      return failed(evalRunId, evalCase, childRunId, failure.getMessage());
    }
  }

  private static EvalCaseResult toResult(
      String evalRunId,
      EvalCase evalCase,
      String childRunId,
      EvalCaseScore score,
      JudgeOutcome judged) {
    boolean judgeFailed = LlmJudgeEvalScorer.JUDGE_ERROR.equals(judged.status());
    boolean passed = score.passed() && !judgeFailed;
    double finalScore = score.deterministicScore();
    if (LlmJudgeEvalScorer.SCORED.equals(judged.status()) && judged.score() != null) {
      finalScore = judged.score();
    }
    List<String> reasons = new ArrayList<>(score.failureReasons());
    if (judgeFailed) {
      reasons.add(LlmJudgeEvalScorer.JUDGE_ERROR);
    }
    return new EvalCaseResult(
        id("ers"),
        evalRunId,
        evalCase.caseId(),
        childRunId,
        passed,
        score.deterministicScore(),
        judged.score(),
        judged.status(),
        judged.detailsJson(),
        finalScore,
        score.schemaValid(),
        score.requiredToolsHit(),
        score.forbiddenToolViolations(),
        score.totalTokens(),
        score.durationMs(),
        reasons);
  }

  private static EvalCaseResult failed(
      String evalRunId, EvalCase evalCase, String childRunId, String message) {
    return new EvalCaseResult(
        id("ers"),
        evalRunId,
        evalCase.caseId(),
        childRunId,
        false,
        0.0,
        null,
        LlmJudgeEvalScorer.SKIPPED,
        null,
        0.0,
        false,
        false,
        0,
        0,
        0L,
        List.of(sanitize(message)));
  }

  private static EvalRun aggregate(
      EvalStartRequest request,
      EvalDataset dataset,
      String evalRunId,
      Instant started,
      List<EvalCaseResult> results) {
    int total = results.size();
    int passed = 0;
    double scoreSum = 0.0;
    double tokenSum = 0.0;
    int forbidden = 0;
    for (EvalCaseResult result : results) {
      if (result.passed()) {
        passed = passed + 1;
      }
      scoreSum = scoreSum + result.finalScore();
      tokenSum = tokenSum + result.totalTokens();
      forbidden = forbidden + result.forbiddenToolViolations();
    }
    double passRate = total == 0 ? 0.0 : (double) passed / (double) total;
    double avgScore = total == 0 ? 0.0 : scoreSum / (double) total;
    double avgTokens = total == 0 ? 0.0 : tokenSum / (double) total;
    return new EvalRun(
        evalRunId,
        dataset.datasetId(),
        blank(request.projectId()) ? dataset.projectId() : request.projectId(),
        blank(request.env()) ? "local" : request.env(),
        blank(request.targetType()) ? "AGENT" : request.targetType(),
        request.targetName(),
        request.baselineEvalRunId(),
        EvalGateStatus.GATE_PASSED,
        List.of(),
        total,
        passed,
        passRate,
        avgScore,
        avgTokens,
        forbidden,
        started,
        Instant.now());
  }

  private static boolean budgetExceeded(EvalStartRequest request, List<EvalCaseResult> results) {
    if (request.maxTotalTokens() == null) {
      return false;
    }
    int sum = 0;
    for (EvalCaseResult result : results) {
      sum = sum + result.totalTokens();
    }
    return sum >= request.maxTotalTokens();
  }

  private static EvalCase withIds(String datasetId, EvalCase evalCase) {
    String caseId = id("ecs");
    if (evalCase.caseId() != null && !evalCase.caseId().isBlank()) {
      caseId = evalCase.caseId();
    }
    return new EvalCase(
        caseId,
        datasetId,
        evalCase.caseKey(),
        evalCase.prompt(),
        evalCase.contextJson(),
        evalCase.expectedSchema(),
        evalCase.requiredTools(),
        evalCase.forbiddenTools(),
        evalCase.expectedKeywords(),
        evalCase.rubricJson(),
        evalCase.maxTokens(),
        evalCase.maxLatencyMs());
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  private static String id(String prefix) {
    return prefix + UUID.randomUUID().toString().replace("-", "");
  }

  private static String sanitize(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}

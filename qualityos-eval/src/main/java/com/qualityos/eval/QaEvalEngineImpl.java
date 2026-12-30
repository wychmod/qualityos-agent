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
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RuntimeContextSnapshot;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.eval.BaselineRegressionGate.GateDecision;
import com.qualityos.eval.LlmJudgeEvalScorer.JudgeOutcome;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 持久化评测引擎。和 059 的 {@code DefaultEvalRunner} 不是同一个类。
 *
 * <p>题目在虚拟线程里并发，许可数由 {@code qualityos.eval.concurrency} 限制。线程切换只通过 {@link RuntimeContextSnapshot}。
 * 每题在 {@link RunCoordinator} 里按 {@link RunMode#EVAL} 受理子运行（{@code childRunId}），并打开项目上下文， 保证子会话、审计与
 * 工具沙箱都落在请求指定的 {@code projectId/env}。
 */
public final class QaEvalEngineImpl implements EvalEngine {

  private static final Logger LOG = LoggerFactory.getLogger(QaEvalEngineImpl.class);

  private static final int MIN_CONCURRENCY = 1;

  private static final String TARGET_WORKFLOW = "WORKFLOW";

  private static final String TARGET_AGENT = "AGENT";

  private static final String BUDGET_REASON = "maxTotalTokens";

  private static final String OWNER = "eval";

  private final EvalDatasetStore datasets;

  private final EvalRunStore runs;

  private final DeterministicEvalScorer scorer;

  private final LlmJudgeEvalScorer judge;

  private final EvalCaseExecutor executor;

  private final RunCoordinator coordinator;

  private final BaselineRegressionGate gate;

  private final int concurrency;

  /** 单测兼容构造：无协调器时只打开本地 {@link RunContext}（生产必须走带协调器的构造）。 */
  public QaEvalEngineImpl(
      EvalDatasetStore datasets,
      EvalRunStore runs,
      DeterministicEvalScorer scorer,
      LlmJudgeEvalScorer judge,
      EvalCaseExecutor executor,
      int concurrency) {
    this(datasets, runs, scorer, judge, executor, null, concurrency);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：RunCoordinator 是注入的共享协作者，本类不返回它也不修改其内部集合。" + "撤销条件：新增暴露该字段的 getter。")
  public QaEvalEngineImpl(
      EvalDatasetStore datasets,
      EvalRunStore runs,
      DeterministicEvalScorer scorer,
      LlmJudgeEvalScorer judge,
      EvalCaseExecutor executor,
      RunCoordinator coordinator,
      int concurrency) {
    this.datasets = datasets;
    this.runs = runs;
    this.scorer = scorer;
    this.judge = judge;
    this.executor = executor;
    this.coordinator = coordinator;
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
    if (datasets.findDataset(datasetId).isPresent()) {
      throw new IllegalArgumentException("评测集不可覆盖：已存在 " + datasetId);
    }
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
    Set<String> keys = new HashSet<>();
    if (cases != null) {
      for (EvalCase evalCase : cases) {
        if (evalCase == null || blank(evalCase.caseKey())) {
          throw new IllegalArgumentException("评测题 caseKey 不能为空");
        }
        if (blank(evalCase.prompt())) {
          throw new IllegalArgumentException("评测题 prompt 不能为空");
        }
        if (!keys.add(evalCase.caseKey())) {
          throw new IllegalArgumentException("评测题 caseKey 重复：" + evalCase.caseKey());
        }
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
    if (blank(request.targetName())) {
      throw new IllegalArgumentException("targetName 不能为空");
    }
    validateTargetType(request.targetType());
    if (request.maxTotalTokens() != null && request.maxTotalTokens() <= 0) {
      throw new IllegalArgumentException("maxTotalTokens 必须大于 0");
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

  private static void validateTargetType(String targetType) {
    if (blank(targetType)) {
      return;
    }
    if (!TARGET_AGENT.equals(targetType) && !TARGET_WORKFLOW.equals(targetType)) {
      throw new IllegalArgumentException("targetType 只支持 AGENT 或 WORKFLOW");
    }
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
    AtomicBoolean budgetHit = new AtomicBoolean(false);
    AtomicInteger tokensUsed = new AtomicInteger(0);
    Integer maxTotalTokens = request.maxTotalTokens();
    try {
      List<Future<EvalCaseResult>> futures = new ArrayList<>(cases.size());
      for (EvalCase evalCase : cases) {
        futures.add(
            pool.submit(
                snapshot.wrapCallable(
                    () ->
                        one(
                            request,
                            evalRunId,
                            evalCase,
                            permits,
                            budgetHit,
                            tokensUsed,
                            maxTotalTokens))));
      }
      List<EvalCaseResult> results = new ArrayList<>(futures.size());
      for (Future<EvalCaseResult> future : futures) {
        EvalCaseResult result = future.get();
        results.add(result);
        if (maxTotalTokens != null && tokensUsed.get() >= maxTotalTokens) {
          budgetHit.set(true);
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
      EvalStartRequest request,
      String evalRunId,
      EvalCase evalCase,
      Semaphore permits,
      AtomicBoolean budgetHit,
      AtomicInteger tokensUsed,
      Integer maxTotalTokens)
      throws InterruptedException {
    if (budgetHit.get()) {
      return skipped(evalRunId, evalCase);
    }
    permits.acquire();
    try {
      if (budgetHit.get()) {
        return skipped(evalRunId, evalCase);
      }
      EvalCaseResult result = scoreOne(request, evalRunId, evalCase);
      if (maxTotalTokens != null) {
        int total = tokensUsed.addAndGet(result.totalTokens());
        if (total >= maxTotalTokens) {
          budgetHit.set(true);
        }
      }
      return result;
    } finally {
      permits.release();
    }
  }

  private EvalCaseResult scoreOne(EvalStartRequest request, String evalRunId, EvalCase evalCase) {
    String childRunId = id("evc");
    ProjectContext project = ProjectContext.ofOrDefault(request.projectId(), request.env());
    boolean accepted = false;
    try (ProjectContextHolder.Scope projectScope = ProjectContextHolder.open(project)) {
      RunContext context;
      if (coordinator != null) {
        coordinator.accept(
            new RunCoordinator.Request(
                childRunId,
                request.targetName(),
                EvalRuns.ENTRY_POINT,
                RunMode.EVAL,
                OWNER,
                TraceContext.traceId(),
                null,
                evalRunId),
            childRunId);
        accepted = true;
        coordinator.publishAccepted(childRunId);
        context = coordinator.context(childRunId);
      } else {
        context = localContext(childRunId, evalRunId);
      }
      try (RunContext.Scope ignored = RunContext.open(context)) {
        EvalCaseExecution execution =
            executor.execute(
                new EvalCaseExecutionRequest(
                    evalCase,
                    childRunId,
                    project.projectId(),
                    project.env(),
                    request.targetType(),
                    request.targetName(),
                    evalRunId));
        String output = execution == null ? "" : execution.outputJson();
        long duration = execution == null ? 0L : execution.durationMs();
        EvalCaseScore score = scorer.score(evalCase, childRunId, output, duration);
        JudgeOutcome judged =
            judge == null ? JudgeOutcome.skipped() : judge.judge(evalCase, output);
        completeIfActive(childRunId);
        return toResult(evalRunId, evalCase, childRunId, score, judged);
      } catch (RuntimeException failure) {
        failIfActive(childRunId, failure);
        LOG.warn("评测用例失败：{}", sanitize(failure.getMessage()));
        return failed(evalRunId, evalCase, childRunId, failure.getMessage());
      }
    } catch (RuntimeException failure) {
      if (accepted) {
        failIfActive(childRunId, failure);
      }
      LOG.warn("评测用例受理或执行失败：{}", sanitize(failure.getMessage()));
      return failed(evalRunId, evalCase, childRunId, failure.getMessage());
    }
  }

  private static RunContext localContext(String childRunId, String evalRunId) {
    return new RunContext(
        childRunId,
        evalRunId,
        "eval-" + childRunId,
        EvalRuns.ENTRY_POINT,
        RunMode.EVAL,
        null,
        new CancellationToken(),
        null);
  }

  private void completeIfActive(String childRunId) {
    if (coordinator == null) {
      return;
    }
    RunRecord record = coordinator.find(childRunId).orElse(null);
    if (record == null || !record.status().isTerminal()) {
      coordinator.complete(childRunId);
    }
  }

  private void failIfActive(String childRunId, RuntimeException failure) {
    if (coordinator == null) {
      return;
    }
    try {
      RunRecord record = coordinator.find(childRunId).orElse(null);
      if (record != null && !record.status().isTerminal()) {
        coordinator.fail(childRunId, failure);
      }
    } catch (RuntimeException ignored) {
      // 终态收敛失败不覆盖用例结果，异常按原路返回。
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

  private static EvalCaseResult skipped(String evalRunId, EvalCase evalCase) {
    return new EvalCaseResult(
        id("ers"),
        evalRunId,
        evalCase.caseId(),
        null,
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
        List.of(BUDGET_REASON));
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
        blank(request.targetType()) ? TARGET_AGENT : request.targetType(),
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

  private static EvalCase withIds(String datasetId, EvalCase evalCase) {
    // 插入时生成新 ID：不信任外部 caseId，避免跨数据集覆盖/改写 dataset_id。
    return new EvalCase(
        id("ecs"),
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

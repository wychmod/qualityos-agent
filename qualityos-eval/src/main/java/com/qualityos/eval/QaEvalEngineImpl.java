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
  public List<EvalCase> listCases(String datasetId) {
    getDataset(datasetId);
    return datasets.listCases(datasetId);
  }

  @Override
  public EvalRunDetail getRun(String evalRunId) {
    EvalRun run = runs.findRun(evalRunId).orElseThrow(() -> new EvalNotFoundException("评测运行不存在"));
    return new EvalRunDetail(run, runs.listResults(evalRunId));
  }

  @Override
  public List<EvalRun> listRuns(String projectId, String env, String datasetId, int limit) {
    String effectiveProject = blank(projectId) ? ProjectContext.DEFAULT.projectId() : projectId;
    String effectiveEnv = blank(env) ? ProjectContext.DEFAULT.env() : env;
    return runs.listRuns(effectiveProject, effectiveEnv, datasetId, limit);
  }

  @Override
  public EvalRunDetail runEval(EvalStartRequest request) {
    if (request == null || blank(request.datasetId())) {
      throw new IllegalArgumentException("datasetId 不能为空");
    }
    EvalDataset dataset = getDataset(request.datasetId());
    // 作用域只解析一次：运行行与每道题的重放必须用同一份，否则会出现「运行标 order/fat、
    // 用例按 default/local 建会话与求值沙箱」。缺省值与 aggregate 的兜底口径保持一致。
    ProjectContext scope = resolveScope(request, dataset);
    List<EvalCase> cases = datasets.listCases(dataset.datasetId());
    String evalRunId = id("evr");
    Instant started = Instant.now();
    List<EvalCaseResult> results = executeAll(request, scope, evalRunId, cases);
    EvalRun aggregate = aggregate(request, dataset, scope, evalRunId, started, results);
    EvalRun gated = applyGate(request, aggregate);
    runs.saveRun(gated, results);
    return new EvalRunDetail(gated, results);
  }

  private static ProjectContext resolveScope(EvalStartRequest request, EvalDataset dataset) {
    String projectId =
        blank(request.projectId())
            ? (blank(dataset.projectId())
                ? ProjectContext.DEFAULT.projectId()
                : dataset.projectId())
            : request.projectId();
    String env = blank(request.env()) ? ProjectContext.DEFAULT.env() : request.env();
    return ProjectContext.ofOrDefault(projectId, env);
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
      EvalStartRequest request, ProjectContext scope, String evalRunId, List<EvalCase> cases) {
    // 快照仍按调用线程捕获（Trace / RunContext 等），项目作用域由每道题自己显式打开：
    // 它必须来自评测请求而不是调用线程，故不放进快照。
    RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
    ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    Semaphore permits = new Semaphore(concurrency);
    try {
      List<Future<EvalCaseResult>> futures = new ArrayList<>(cases.size());
      for (EvalCase evalCase : cases) {
        futures.add(
            pool.submit(
                snapshot.wrapCallable(() -> one(request, scope, evalRunId, evalCase, permits))));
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
      EvalStartRequest request,
      ProjectContext scope,
      String evalRunId,
      EvalCase evalCase,
      Semaphore permits)
      throws InterruptedException {
    permits.acquire();
    try {
      return scoreOne(request, scope, evalRunId, evalCase);
    } finally {
      permits.release();
    }
  }

  private EvalCaseResult scoreOne(
      EvalStartRequest request, ProjectContext scope, String evalRunId, EvalCase evalCase) {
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
    // PRD-Q02：用例重放必须显式打开评测请求的 (projectId, env)。调用线程可能是 CLI 主线程
    // （只有请求记录带作用域、ThreadLocal 为空）或另一项目的运行线程，依赖调用线程残留状态会让
    // 用例新建的会话、审计打标、沙箱与 MCP 求值全部落回 default/local，等于跨项目读错策略。
    try (RunContext.Scope ignored = RunContext.open(context);
        ProjectContextHolder.Scope projectScope = ProjectContextHolder.open(scope)) {
      EvalCaseExecution execution =
          executor.execute(
              new EvalCaseExecutionRequest(
                  evalCase,
                  childRunId,
                  scope.projectId(),
                  scope.env(),
                  request.targetType(),
                  request.targetName(),
                  evalRunId));
      String output = execution == null ? "" : execution.outputJson();
      long duration = execution == null ? 0L : execution.durationMs();
      // 工作流目标把模型调用落在各节点子运行上，必须把那份 runId 集合一并交给评分器。
      List<String> auditRunIds = execution == null ? List.of() : execution.auditRunIds();
      EvalCaseScore score = scorer.score(evalCase, auditRunIds, childRunId, output, duration);
      JudgeOutcome judged =
          judge == null
              ? JudgeOutcome.skipped()
              : judge.judge(evalCase, output, request.judgeProfile());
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
      ProjectContext scope,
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
        scope.projectId(),
        scope.env(),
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

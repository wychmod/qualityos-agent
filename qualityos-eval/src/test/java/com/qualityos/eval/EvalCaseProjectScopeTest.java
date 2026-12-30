package com.qualityos.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseExecutor;
import com.qualityos.core.eval.EvalCaseResult;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalDatasetStore;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalRunStore;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.RunAuditReader;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * TC-Q02-09：评测用例重放期间的活动项目作用域必须等于评测请求的 {@code (projectId, env)}。
 *
 * <p>评测入口有三条：Web（{@code EvalApiController} 已 reconcile 并打开作用域）、CLI（{@code qos-agent eval run
 * --project/--env} 只把值塞进请求记录，不打开线程作用域）、内部调用（{@code RunMode.EVAL} 下由别的运行触发，调用线程 可能是 {@code (default,
 * local)} 或另一个项目）。用例重放会新建 {@code Session}、写审计并把 MCP/Sandbox 按活动作用域求值，
 * 因此作用域必须由引擎按请求显式打开，不能依赖调用线程的残留状态。
 */
class EvalCaseProjectScopeTest {

  private static final ProjectContext ORDER_FAT = new ProjectContext("order", "fat");

  @AfterEach
  void clearScope() {
    ProjectContextHolder.clear();
  }

  @Test
  @DisplayName("TC-Q02-09 评测用例重放期活动作用域等于评测请求的 (order, fat)")
  void caseExecutionRunsInRequestedProjectScope() {
    MemoryStore store = new MemoryStore();
    ScopeRecordingExecutor executor = new ScopeRecordingExecutor();
    QaEvalEngineImpl engine =
        new QaEvalEngineImpl(
            store, store, new DeterministicEvalScorer(new EmptyAudits(), null), null, executor, 1);
    EvalDataset dataset =
        engine.importDataset(
            new EvalDataset(
                null, "order", "golden", "1.0", EvalTaskType.TEST_CASE_GEN, null, Instant.now()),
            List.of(
                new EvalCase(
                    "case-1", null, "case-1", "prompt", null, null, List.of(), List.of(), List.of(),
                    null, null, null)));

    // 调用线程没有显式作用域：等价于 CLI 进程的主线程。
    EvalRunDetail detail =
        engine.runEval(
            new EvalStartRequest(
                ORDER_FAT.projectId(),
                ORDER_FAT.env(),
                dataset.datasetId(),
                "AGENT",
                "qa",
                null,
                null,
                null));

    assertThat(detail.results()).hasSize(1);
    EvalCaseResult result = detail.results().get(0);
    assertThat(result.passed()).as("重放失败原因：%s", result.failureReasons()).isTrue();
    assertThat(executor.observed).containsExactly(ORDER_FAT);
    assertThat(executor.requestedScopes).containsExactly(ORDER_FAT);
    assertThat(ProjectContextHolder.currentOrNull()).as("调用线程作用域必须复原").isNull();
  }

  /** 记录执行器看到的活动作用域；null 表示未打开（即会落回 default/local）。 */
  private static final class ScopeRecordingExecutor implements EvalCaseExecutor {

    private final List<ProjectContext> observed = new CopyOnWriteArrayList<>();

    private final List<ProjectContext> requestedScopes = new CopyOnWriteArrayList<>();

    @Override
    public EvalCaseExecution execute(EvalCaseExecutionRequest request) {
      ProjectContext current = ProjectContextHolder.currentOrNull();
      observed.add(current == null ? ProjectContext.DEFAULT : current);
      requestedScopes.add(new ProjectContext(request.projectId(), request.env()));
      return new EvalCaseExecution(request.childRunId(), "{}", 1L);
    }
  }

  private static final class EmptyAudits implements RunAuditReader {

    @Override
    public RunAuditSnapshot readByRunId(String runId) {
      return new RunAuditSnapshot(runId, List.of(), List.of());
    }
  }

  private static final class MemoryStore implements EvalDatasetStore, EvalRunStore {

    private final Map<String, EvalDataset> datasets = new ConcurrentHashMap<>();

    private final Map<String, List<EvalCase>> cases = new ConcurrentHashMap<>();

    private final Map<String, EvalRun> runs = new ConcurrentHashMap<>();

    @Override
    public void saveDataset(EvalDataset dataset, List<EvalCase> caseRows) {
      datasets.put(dataset.datasetId(), dataset);
      cases.put(dataset.datasetId(), List.copyOf(caseRows));
    }

    @Override
    public Optional<EvalDataset> findDataset(String datasetId) {
      return Optional.ofNullable(datasets.get(datasetId));
    }

    @Override
    public List<EvalDataset> listDatasets(String projectId) {
      return datasets.values().stream()
          .filter(dataset -> dataset.projectId().equals(projectId))
          .toList();
    }

    @Override
    public List<EvalCase> listCases(String datasetId) {
      return cases.getOrDefault(datasetId, List.of());
    }

    @Override
    public void saveRun(EvalRun run, List<EvalCaseResult> caseResults) {
      runs.put(run.evalRunId(), run);
    }

    @Override
    public Optional<EvalRun> findRun(String evalRunId) {
      return Optional.ofNullable(runs.get(evalRunId));
    }

    @Override
    public List<EvalCaseResult> listResults(String evalRunId) {
      return List.of();
    }
  }
}

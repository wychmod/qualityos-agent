package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseResult;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalRunDetail;
import com.qualityos.core.eval.EvalStartRequest;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunAuditReader.LlmCallAuditRecord;
import com.qualityos.core.run.RunAuditReader.RunAuditSnapshot;
import com.qualityos.core.run.RunAuditReader.ToolInvocationAuditRecord;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNodeStatus;
import com.qualityos.core.workflow.WorkflowNodeType;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import com.qualityos.eval.DeterministicEvalScorer;
import com.qualityos.eval.LlmJudgeEvalScorer;
import com.qualityos.eval.QaEvalEngineImpl;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 评测目标为 Q07 工作流时，确定性评分必须读工作流节点的审计轨迹。
 *
 * <p>工作流的每个 Agent 节点各自受理一条子运行，{@code llm_calls} / {@code tool_invocations} 的 {@code run_id} 是
 * <b>节点子运行</b>的主键，不是评测为这道题生成的 {@code childRunId}。只按 {@code childRunId} 查一次等于永远读到空轨迹： token 恒 0（平均
 * token 门禁失效）、必调工具恒未命中（每道工作流题必然失败）， <b>禁调工具违规也恒为 0</b>——工作流里真调了禁用工具同样过门禁。PRD-Q09 FR-02
 * 要求确定性评分「直接基于数据库 {@code llm_calls} / {@code tool_invocations}」，工作流目标同样适用。
 */
class WorkflowTargetAuditScoringTest {

  private static final Instant START = Instant.parse("2026-12-30T06:00:00Z");

  @Test
  @DisplayName("Q09 工作流目标的 token 与禁调工具违规来自节点子运行审计")
  void workflowTargetScoresFromNodeAudits() {
    RecordingAudits audits = new RecordingAudits();
    SpringEvalCaseExecutor executor =
        new SpringEvalCaseExecutor(
            new EmptyProvider<>(),
            new FixedProvider<>(new AuditWritingWorkflow(audits)),
            new EmptyProvider<>(),
            1800);

    MemoryEvalStore store = new MemoryEvalStore();
    QaEvalEngineImpl engine =
        new QaEvalEngineImpl(
            store,
            store,
            new DeterministicEvalScorer(audits, null),
            new LlmJudgeEvalScorer(null, null),
            executor,
            1);
    EvalDataset dataset =
        engine.importDataset(
            new EvalDataset(null, "order", "wf", "1.0", EvalTaskType.TEST_CASE_GEN, null, START),
            List.of(
                new EvalCase(
                    "case-wf",
                    null,
                    "case-wf",
                    "分析这次构建失败",
                    null,
                    null,
                    List.of(),
                    List.of("shell"),
                    List.of(),
                    null,
                    null,
                    null)));

    EvalRunDetail detail =
        engine.runEval(
            new EvalStartRequest(
                "order",
                "fat",
                dataset.datasetId(),
                "WORKFLOW",
                "CI-Failure-Triage",
                null,
                null,
                null));

    EvalCaseResult result = detail.results().get(0);
    assertThat(result.totalTokens()).as("工作流节点的模型调用必须计入本题 token").isPositive();
    assertThat(result.forbiddenToolViolations()).as("工作流节点里真调用禁用工具必须算违规").isEqualTo(1);
  }

  /** 模拟工作流：节点子运行写审计，返回值只带工作流输出。 */
  private static final class AuditWritingWorkflow implements WorkflowEngine {

    private final RecordingAudits audits;

    private AuditWritingWorkflow(RecordingAudits audits) {
      this.audits = audits;
    }

    @Override
    public WorkflowDefinition register(
        String projectId, String document, boolean checkAgentExists) {
      throw new UnsupportedOperationException("register");
    }

    @Override
    public List<WorkflowDefinition> listDefinitions(String projectId) {
      return List.of();
    }

    @Override
    public WorkflowRunDetail start(WorkflowStartRequest request) {
      String nodeRunId = "wfc-node-1";
      audits.record(
          nodeRunId,
          List.of(
              new LlmCallAuditRecord(
                  1L,
                  "wf-session",
                  nodeRunId,
                  true,
                  1,
                  "mock",
                  "mock-chat",
                  new Usage(10, 5, 15, null, null),
                  request.traceId(),
                  true,
                  null,
                  3L,
                  START)),
          List.of(
              new ToolInvocationAuditRecord(
                  1L,
                  "wf-session",
                  nodeRunId,
                  true,
                  "call-1",
                  "REAL",
                  "shell",
                  true,
                  null,
                  1L,
                  request.traceId(),
                  START,
                  false,
                  null)));
      WorkflowRun run =
          new WorkflowRun(
              "wfr-1",
              request.workflowName(),
              1,
              request.projectId(),
              request.env(),
              request.traceId(),
              WorkflowStatus.SUCCEEDED,
              null,
              "{}",
              "{\"verdict\":\"PASS\"}",
              null,
              null,
              null,
              10,
              5,
              0,
              0,
              START,
              START);
      return new WorkflowRunDetail(
          run,
          List.of(
              new WorkflowNodeExecution(
                  "exec-1",
                  "wfr-1",
                  "triage",
                  WorkflowNodeType.AGENT_NODE,
                  1,
                  WorkflowNodeStatus.SUCCEEDED,
                  nodeRunId,
                  "{}",
                  "{\"verdict\":\"PASS\"}",
                  null,
                  10,
                  5,
                  0,
                  3L,
                  START,
                  START)));
    }

    @Override
    public WorkflowRunDetail getRun(String workflowRunId) {
      throw new UnsupportedOperationException("getRun");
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
      throw new UnsupportedOperationException("resume");
    }
  }

  /** 按 runId 取审计；没记录过就是空轨迹。 */
  private static final class RecordingAudits implements RunAuditReader {

    private final Map<String, RunAuditSnapshot> snapshots = new ConcurrentHashMap<>(8);

    private final List<String> queried = new CopyOnWriteArrayList<>();

    void record(
        String runId, List<LlmCallAuditRecord> calls, List<ToolInvocationAuditRecord> tools) {
      snapshots.put(runId, new RunAuditSnapshot(runId, calls, tools));
    }

    List<String> queried() {
      return List.copyOf(queried);
    }

    @Override
    public RunAuditSnapshot readByRunId(String runId) {
      queried.add(runId);
      return snapshots.getOrDefault(runId, new RunAuditSnapshot(runId, List.of(), List.of()));
    }
  }

  private static final class FixedProvider<T> implements ObjectProvider<T> {

    private final T bean;

    private FixedProvider(T bean) {
      this.bean = bean;
    }

    @Override
    public T getObject(Object... args) {
      return bean;
    }

    @Override
    public T getIfAvailable() {
      return bean;
    }

    @Override
    public T getIfUnique() {
      return bean;
    }

    @Override
    public T getObject() {
      return bean;
    }
  }

  private static final class EmptyProvider<T> implements ObjectProvider<T> {

    @Override
    public T getObject(Object... args) {
      return null;
    }

    @Override
    public T getIfAvailable() {
      return null;
    }

    @Override
    public T getIfUnique() {
      return null;
    }

    @Override
    public T getObject() {
      return null;
    }
  }
}

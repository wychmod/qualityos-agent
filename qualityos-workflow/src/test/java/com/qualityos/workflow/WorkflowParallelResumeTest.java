package com.qualityos.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNodeStatus;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import java.time.Clock;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * TC-Q07-05（并行分支）：一个分支失败后并行节点本身不是 {@code SUCCEEDED}，续跑必须重新执行该分支。
 *
 * <p>缺陷形态：续跑跳过集合按「最新一条记录」判定，而失败分支新起的 {@code RUNNING} 行会覆盖它自己的 {@code FAILED}、 同时整段并行分支的汇总状态是 {@code
 * FAILED}，于是续跑把并行节点整体当作「未成功」重跑，而分支又被上一轮残留的 {@code SUCCEEDED} 行跳过，结果一个分支都不执行、并行节点却按「全部分支成功」收口。
 */
class WorkflowParallelResumeTest {

  private static final String GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"ok\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";

  @Test
  @DisplayName("并行分支失败后续跑：失败分支必须重跑并成功，成功分支不得重跑")
  void resumeRerunsFailedParallelBranch() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    Set<String> failed = ConcurrentHashMap.newKeySet();
    ConcurrentHashMap<String, Integer> executions = new ConcurrentHashMap<>();
    WorkflowAgentInvoker agents =
        call -> {
          executions.merge(call.nodeId(), 1, Integer::sum);
          if ("b2".equals(call.nodeId()) && failed.add(call.nodeId())) {
            return new WorkflowAgentOutcome(false, false, null, "boom", "child-b2-1", 0, 0, 0);
          }
          return new WorkflowAgentOutcome(
              true,
              false,
              GATE,
              null,
              "child-" + call.nodeId() + "-" + executions.get(call.nodeId()),
              1,
              0,
              0);
        };
    try (DefaultWorkflowEngine engine = engine(store, agents)) {
      engine.register("order", parallelYaml("parallel-resume-branch"), true);
      WorkflowRunDetail failedRun =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "parallel-resume-branch", "{}", null, null, null, false, null));
      assertThat(failedRun.run().status()).isEqualTo(WorkflowStatus.FAILED);
      assertThat(status(failedRun, "b1")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
      assertThat(lastStatus(failedRun, "b2")).isEqualTo(WorkflowNodeStatus.FAILED);

      WorkflowRunDetail resumed = engine.resume(failedRun.run().workflowRunId());

      assertThat(executions.get("b2")).as("失败分支必须在续跑时重新执行").isEqualTo(2);
      assertThat(lastStatus(resumed, "b2")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
      assertThat(executions.get("b1")).as("已成功分支不得重跑").isEqualTo(1);
      assertThat(lastStatus(resumed, "after")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
      assertThat(resumed.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
    }
  }

  private static DefaultWorkflowEngine engine(
      MemoryWorkflowStore store, WorkflowAgentInvoker agents) {
    ProfileRegistry profiles =
        new ProfileRegistry() {
          @Override
          public boolean exists(String name) {
            return name != null;
          }
        };
    return new DefaultWorkflowEngine(
        store,
        new WorkflowDocuments(),
        new WorkflowGraphValidator(profiles, QaSchemaCatalog.shared()),
        null,
        agents,
        child -> {},
        null,
        null,
        null,
        Clock.systemUTC());
  }

  private static WorkflowNodeStatus status(WorkflowRunDetail detail, String nodeId) {
    WorkflowNodeStatus found = null;
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      if (nodeId.equals(execution.nodeId())) {
        found = execution.status();
      }
    }
    return found;
  }

  /** 最新一条（按 startedAt 再按 attempt）记录的状态，即终态视图。 */
  private static WorkflowNodeStatus lastStatus(WorkflowRunDetail detail, String nodeId) {
    WorkflowNodeExecution latest = null;
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      if (nodeId.equals(execution.nodeId())) {
        latest = execution;
      }
    }
    return latest == null ? null : latest.status();
  }

  private static String parallelYaml(String name) {
    return """
        name: %s
        version: 1
        entryNode: fanout
        nodes:
          - id: fanout
            type: PARALLEL_BRANCH_NODE
            branches: [b1, b2]
            maxParallelBranches: 2
          - id: b1
            type: AGENT_NODE
            agentName: qa-risk
            outputSchema: qa.quality_gate.v1
            promptTemplate: one
          - id: b2
            type: AGENT_NODE
            agentName: qa-risk
            outputSchema: qa.quality_gate.v1
            promptTemplate: two
          - id: after
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: after
        edges:
          - from: fanout
            to: after
        """
        .formatted(name);
  }
}

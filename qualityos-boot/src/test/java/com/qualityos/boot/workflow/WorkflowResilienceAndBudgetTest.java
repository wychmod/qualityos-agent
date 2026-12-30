package com.qualityos.boot.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNodeStatus;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import com.qualityos.workflow.DefaultWorkflowEngine;
import com.qualityos.workflow.MemoryWorkflowStore;
import com.qualityos.workflow.WorkflowAgentCall;
import com.qualityos.workflow.WorkflowAgentInvoker;
import com.qualityos.workflow.WorkflowAgentOutcome;
import com.qualityos.workflow.WorkflowDocuments;
import com.qualityos.workflow.WorkflowGraphValidator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-Q07-04 / 05 / 06：并行取消、续跑跳过成功节点、令牌预算熔断。 */
class WorkflowResilienceAndBudgetTest {

  private static final String GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"ok\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";

  @Test
  @DisplayName("TC-Q07-04 三条并行分支带上项目和 trace，取消后下游跳过")
  void parallelCancelSkipsDownstream() throws Exception {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    CopyOnWriteArrayList<String> projects = new CopyOnWriteArrayList<>();
    CopyOnWriteArrayList<String> traces = new CopyOnWriteArrayList<>();
    CopyOnWriteArrayList<String> children = new CopyOnWriteArrayList<>();
    WorkflowAgentInvoker agents =
        call -> {
          String child = "wfc" + UUID.randomUUID().toString().replace("-", "");
          call.bindChildRun().accept(child);
          children.add(child);
          projects.add(ProjectContextHolder.current().projectId());
          traces.add(TraceContext.traceId());
          waitUntilCancelled(call);
          return new WorkflowAgentOutcome(false, true, null, "cancelled", child, 0, 0, 0);
        };
    try (DefaultWorkflowEngine engine = engine(store, agents)) {
      engine.register("order", parallelYaml(), true);
      WorkflowRunDetail started;
      try (ProjectContextHolder.Scope ignored =
              ProjectContextHolder.open(new ProjectContext("order", "fat"));
          TraceContext.Scope trace = TraceContext.openIfAbsent()) {
        started =
            engine.start(
                new WorkflowStartRequest(
                    "order",
                    "fat",
                    "parallel-cancel",
                    "{}",
                    null,
                    null,
                    null,
                    true,
                    trace.traceId()));
      }
      String runId = started.run().workflowRunId();
      awaitChildren(engine, runId);
      engine.cancel(runId);
      WorkflowRunDetail done = awaitTerminal(engine, runId);
      assertThat(done.run().status()).isEqualTo(WorkflowStatus.CANCELLED);
      assertThat(projects).containsOnly("order");
      assertThat(traces).allMatch(id -> id != null && !id.isBlank());
      assertThat(children).hasSize(3);
      assertThat(status(done, "after")).isEqualTo(WorkflowNodeStatus.SKIPPED);
      for (String child : children) {
        assertThat(nodeByChild(done, child).status()).isEqualTo(WorkflowNodeStatus.CANCELLED);
      }
    }
  }

  @Test
  @DisplayName("TC-Q07-05 节点 2 失败后续跑跳过节点 1")
  void resumeSkipsSucceededNode() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    Set<String> failed = ConcurrentHashMap.newKeySet();
    WorkflowAgentInvoker agents =
        call -> {
          if ("n2".equals(call.nodeId()) && failed.add(call.nodeId())) {
            return new WorkflowAgentOutcome(false, false, null, "boom", "child-n2", 0, 0, 0);
          }
          return new WorkflowAgentOutcome(
              true, false, GATE, null, "child-" + call.nodeId(), 1, 0, 0);
        };
    try (DefaultWorkflowEngine engine = engine(store, agents)) {
      engine.register("order", serialYaml(), true);
      WorkflowRunDetail failedRun =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "resume-three", "{}", null, null, null, false, null));
      assertThat(failedRun.run().status()).isEqualTo(WorkflowStatus.FAILED);
      assertThat(count(failedRun, "n1")).isEqualTo(1);
      assertThat(status(failedRun, "n2")).isEqualTo(WorkflowNodeStatus.FAILED);
      assertThat(status(failedRun, "n3")).isEqualTo(WorkflowNodeStatus.SKIPPED);
      WorkflowRunDetail resumed = engine.resume(failedRun.run().workflowRunId());
      assertThat(resumed.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
      assertThat(count(resumed, "n1")).isEqualTo(1);
      assertThat(status(resumed, "n2")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
      assertThat(status(resumed, "n3")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
    }
  }

  @Test
  @DisplayName("耗尽的重试环续跑不得报成功，已成功节点不再执行")
  void resumeOfExhaustedRetryStaysFailed() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    String blocked =
        "{\"verdict\":\"BLOCK\",\"summary\":\"blocked\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";
    WorkflowAgentInvoker agents =
        call -> {
          if ("check".equals(call.nodeId())) {
            return new WorkflowAgentOutcome(true, false, blocked, null, "child-check", 1, 0, 0);
          }
          return new WorkflowAgentOutcome(
              true, false, GATE, null, "child-" + call.nodeId(), 1, 0, 0);
        };
    try (DefaultWorkflowEngine engine = engine(store, agents)) {
      engine.register("order", retryYaml(), true);
      WorkflowRunDetail failedRun =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "retry-resume", "{}", null, null, null, false, null));
      assertThat(failedRun.run().status()).isEqualTo(WorkflowStatus.FAILED);
      assertThat(failedRun.run().stopReason()).isEqualTo("retry exhausted");
      int checkRuns = count(failedRun, "check");
      int healRuns = count(failedRun, "heal");
      WorkflowRunDetail resumed = engine.resume(failedRun.run().workflowRunId());
      assertThat(resumed.run().status()).isEqualTo(WorkflowStatus.FAILED);
      assertThat(count(resumed, "check")).isEqualTo(checkRuns);
      assertThat(count(resumed, "heal")).isEqualTo(healRuns);
      assertThat(count(resumed, "done")).isEqualTo(1);
      assertThat(status(resumed, "done")).isEqualTo(WorkflowNodeStatus.SKIPPED);
    }
  }

  @Test
  @DisplayName("续跑并行节点时跳过已经成功的分支")
  void resumeSkipsSucceededParallelBranch() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    Set<String> failed = ConcurrentHashMap.newKeySet();
    WorkflowAgentInvoker agents =
        call -> {
          if ("b2".equals(call.nodeId()) && failed.add(call.nodeId())) {
            return new WorkflowAgentOutcome(false, false, null, "boom", "child-b2", 0, 0, 0);
          }
          return new WorkflowAgentOutcome(
              true, false, GATE, null, "child-" + call.nodeId(), 1, 0, 0);
        };
    try (DefaultWorkflowEngine engine = engine(store, agents)) {
      engine.register("order", parallelResumeYaml(), true);
      WorkflowRunDetail failedRun =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "parallel-resume", "{}", null, null, null, false, null));
      assertThat(failedRun.run().status()).isEqualTo(WorkflowStatus.FAILED);
      assertThat(count(failedRun, "b1")).isEqualTo(1);
      assertThat(status(failedRun, "b1")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
      WorkflowRunDetail resumed = engine.resume(failedRun.run().workflowRunId());
      assertThat(resumed.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
      assertThat(count(resumed, "b1")).isEqualTo(1);
      assertThat(status(resumed, "b2")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
      assertThat(status(resumed, "after")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
    }
  }

  @Test
  @DisplayName("TC-Q07-06 令牌超过 500 后熔断，当前节点保持成功")
  void budgetStopsAfterSecondNode() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    WorkflowAgentInvoker agents =
        call -> {
          int prompt = "n1".equals(call.nodeId()) ? 450 : 100;
          return new WorkflowAgentOutcome(
              true, false, GATE, null, "child-" + call.nodeId(), prompt, 0, 0);
        };
    try (DefaultWorkflowEngine engine = engine(store, agents)) {
      engine.register("order", serialYaml(), true);
      WorkflowRunDetail detail =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "resume-three", "{}", 500, null, null, false, null));
      assertThat(detail.run().status()).isEqualTo(WorkflowStatus.BUDGET_EXCEEDED);
      assertThat(detail.run().totalTokens()).isEqualTo(550);
      assertThat(status(detail, "n2")).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
      assertThat(status(detail, "n3")).isEqualTo(WorkflowNodeStatus.SKIPPED);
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

  private static void waitUntilCancelled(WorkflowAgentCall call) throws RuntimeException {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    while (Instant.now().isBefore(deadline)) {
      if (call.cancelled() != null && call.cancelled().getAsBoolean()) {
        return;
      }
      try {
        Thread.sleep(20L);
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  private static void awaitChildren(DefaultWorkflowEngine engine, String runId)
      throws InterruptedException {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    while (Instant.now().isBefore(deadline)) {
      int bound = 0;
      for (WorkflowNodeExecution execution : engine.getRun(runId).nodeExecutions()) {
        if (execution.childRunId() != null && execution.status() == WorkflowNodeStatus.RUNNING) {
          bound = bound + 1;
        }
      }
      if (bound >= 3) {
        return;
      }
      Thread.sleep(20L);
    }
    throw new AssertionError("并行分支没有在时限内绑上子运行");
  }

  private static WorkflowRunDetail awaitTerminal(DefaultWorkflowEngine engine, String runId)
      throws InterruptedException {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    WorkflowRunDetail detail = engine.getRun(runId);
    while (Instant.now().isBefore(deadline) && !detail.run().status().terminal()) {
      Thread.sleep(20L);
      detail = engine.getRun(runId);
    }
    return detail;
  }

  private static WorkflowNodeStatus status(WorkflowRunDetail detail, String nodeId) {
    WorkflowNodeStatus latest = null;
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      if (nodeId.equals(execution.nodeId())) {
        latest = execution.status();
      }
    }
    return latest;
  }

  private static int count(WorkflowRunDetail detail, String nodeId) {
    int found = 0;
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      if (nodeId.equals(execution.nodeId())) {
        found = found + 1;
      }
    }
    return found;
  }

  private static WorkflowNodeExecution nodeByChild(WorkflowRunDetail detail, String child) {
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      if (child.equals(execution.childRunId())) {
        return execution;
      }
    }
    throw new AssertionError("缺少子运行 " + child);
  }

  private static String parallelYaml() {
    return """
        name: parallel-cancel
        version: 1
        entryNode: fanout
        nodes:
          - id: fanout
            type: PARALLEL_BRANCH_NODE
            branches: [b1, b2, b3]
            maxParallelBranches: 3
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
          - id: b3
            type: AGENT_NODE
            agentName: qa-risk
            outputSchema: qa.quality_gate.v1
            promptTemplate: three
          - id: after
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: after
        edges:
          - from: fanout
            to: after
        """;
  }

  private static String serialYaml() {
    return """
        name: resume-three
        version: 1
        entryNode: n1
        nodes:
          - id: n1
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: one
          - id: n2
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: two
          - id: n3
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: three
        edges:
          - from: n1
            to: n2
          - from: n2
            to: n3
        """;
  }

  private static String retryYaml() {
    return """
        name: retry-resume
        version: 1
        entryNode: check
        nodes:
          - id: check
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: check
          - id: gate
            type: CONDITION_GATE_NODE
            cases:
              - when: '$.verdict == "PASS"'
                target: done
            defaultTarget: heal
          - id: heal
            type: AGENT_NODE
            agentName: qa-healer
            outputSchema: qa.quality_gate.v1
            promptTemplate: heal
          - id: done
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: done
        edges:
          - from: check
            to: gate
        retryEdges:
          - from: gate
            to: heal
            condition: '$.verdict != "PASS"'
            maxAttempts: 1
          - from: heal
            to: check
            condition: "$.summary != null"
            maxAttempts: 1
        """;
  }

  private static String parallelResumeYaml() {
    return """
        name: parallel-resume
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
        """;
  }
}

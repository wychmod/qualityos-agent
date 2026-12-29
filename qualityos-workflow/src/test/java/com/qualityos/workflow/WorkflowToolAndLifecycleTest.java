package com.qualityos.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolAuthorizationService;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNodeStatus;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** D3 / D4：工具节点受限授权与上下文、取消/超时硬截止、启动对账与孤立运行收敛。 */
class WorkflowToolAndLifecycleTest {

  private static final String GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"ok\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";

  @Test
  @DisplayName("D3 工具节点在受限 ToolGrant + RunContext + 项目作用域内执行，无 Profile 也不绕过授权")
  void toolNodeRunsWithRestrictedGrantAndRunContext() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    AtomicReference<String> runId = new AtomicReference<>();
    AtomicReference<Set<String>> granted = new AtomicReference<>();
    AtomicReference<Boolean> profileNull = new AtomicReference<>();
    AtomicReference<String> project = new AtomicReference<>();
    AtomicInteger invocations = new AtomicInteger();
    QualityTool shell =
        tool(
            "shell",
            input -> {
              invocations.incrementAndGet();
              RunContext context = RunContext.current();
              runId.set(context == null ? null : context.runId());
              granted.set(
                  context == null || context.toolGrant() == null
                      ? Set.of()
                      : context.toolGrant().directTools());
              profileNull.set(ProfileContext.current() == null);
              project.set(ProjectContextHolder.current().projectId());
              return ToolResult.success("{\"ok\":true}");
            });
    ToolCatalog catalog = catalog(shell);
    ToolExecutor executor = executor(catalog);
    try (DefaultWorkflowEngine engine =
        new DefaultWorkflowEngine(
            store,
            new WorkflowDocuments(),
            validator(),
            executor,
            null,
            null,
            null,
            null,
            null,
            Clock.systemUTC(),
            Set.of("shell"))) {
      engine.register("order", toolYaml("tool-sec", "shell"), true);
      try (ProjectContextHolder.Scope ignored =
          ProjectContextHolder.open(new ProjectContext("order", "fat"))) {
        WorkflowRunDetail detail =
            engine.start(
                new WorkflowStartRequest(
                    "order", "fat", "tool-sec", "{}", null, null, null, false, null));

        assertThat(detail.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
        assertThat(invocations.get()).isEqualTo(1);
        assertThat(runId.get()).isEqualTo(detail.run().workflowRunId());
        assertThat(granted.get()).containsExactly("shell");
        assertThat(profileNull.get()).isTrue();
        assertThat(project.get()).isEqualTo("order");
        assertThat(node(detail, "t").status()).isEqualTo(WorkflowNodeStatus.SUCCEEDED);
      }
    }
  }

  @Test
  @DisplayName("D3 白名单外工具节点直接失败且不调用工具执行器")
  void toolOutsideWhitelistIsDenied() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    AtomicInteger invocations = new AtomicInteger();
    QualityTool other =
        tool(
            "other",
            input -> {
              invocations.incrementAndGet();
              return ToolResult.success("{\"ok\":true}");
            });
    ToolExecutor executor = executor(catalog(other));
    try (DefaultWorkflowEngine engine =
        new DefaultWorkflowEngine(
            store,
            new WorkflowDocuments(),
            validator(),
            executor,
            null,
            null,
            null,
            null,
            null,
            Clock.systemUTC(),
            Set.of("shell"))) {
      engine.register("order", toolYaml("tool-denied", "other"), true);
      WorkflowRunDetail detail =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "tool-denied", "{}", null, null, null, false, null));

      assertThat(detail.run().status()).isEqualTo(WorkflowStatus.FAILED);
      assertThat(invocations.get()).isZero();
      assertThat(node(detail, "t").status()).isEqualTo(WorkflowNodeStatus.FAILED);
      assertThat(node(detail, "t").errorMessage()).contains("WORKFLOW_TOOL_NOT_ALLOWED");
    }
  }

  @Test
  @DisplayName("D4 取消中断阻塞工具节点、立即落 CANCELLED 终态并允许 resume")
  void cancelInterruptsToolAndAllowsResume() throws Exception {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    CountDownLatch started = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();
    AtomicInteger invocations = new AtomicInteger();
    QualityTool shell =
        tool(
            "shell",
            input -> {
              int attempt = invocations.incrementAndGet();
              if (attempt == 1) {
                started.countDown();
                try {
                  new CountDownLatch(1).await();
                } catch (InterruptedException failure) {
                  interrupted.set(true);
                  Thread.currentThread().interrupt();
                  return ToolResult.failure("interrupted", false);
                }
              }
              return ToolResult.success("{\"ok\":true}");
            });
    try (DefaultWorkflowEngine engine =
        new DefaultWorkflowEngine(
            store,
            new WorkflowDocuments(),
            validator(),
            executor(catalog(shell)),
            null,
            null,
            null,
            null,
            null,
            Clock.systemUTC(),
            Set.of("shell"))) {
      engine.register("order", toolYaml("tool-cancel", "shell"), true);
      WorkflowRunDetail startedRun =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "tool-cancel", "{}", null, null, null, true, null));
      String runId = startedRun.run().workflowRunId();
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

      WorkflowRunDetail cancelled = engine.cancel(runId);

      assertThat(cancelled.run().status()).isEqualTo(WorkflowStatus.CANCELLED);
      assertThat(cancelled.run().finishedAt()).isNotNull();
      awaitTrue(interrupted, Duration.ofSeconds(2));
      assertThat(interrupted.get()).isTrue();
      assertThat(node(cancelled, "t").status()).isEqualTo(WorkflowNodeStatus.CANCELLED);
      WorkflowRunDetail resumed = engine.resume(runId);
      assertThat(resumed.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
      assertThat(invocations.get()).isEqualTo(2);
    }
  }

  @Test
  @DisplayName("D4 节点内部硬截止：忽略中断的工具节点也会在超时后收敛为 TIMED_OUT")
  void timeoutInsideToolNodeCutsOffHardDeadline() throws Exception {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    CountDownLatch entered = new CountDownLatch(1);
    QualityTool stubborn =
        tool(
            "shell",
            input -> {
              entered.countDown();
              long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3000L);
              while (System.nanoTime() < deadline) {
                try {
                  Thread.sleep(50L);
                } catch (InterruptedException ignored) {
                  // 模拟不响应中断的工具实现。
                }
              }
              return ToolResult.success("{\"ok\":true}");
            });
    try (DefaultWorkflowEngine engine =
        new DefaultWorkflowEngine(
            store,
            new WorkflowDocuments(),
            validator(),
            executor(catalog(stubborn)),
            null,
            null,
            null,
            null,
            null,
            Clock.systemUTC(),
            Set.of("shell"))) {
      engine.register("order", toolThenAgentYaml(), true);
      long startedAt = System.nanoTime();
      WorkflowRunDetail startedRun =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "tool-timeout", "{}", null, 1, null, true, null));
      String runId = startedRun.run().workflowRunId();
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

      WorkflowRunDetail done = awaitTerminal(engine, runId, Duration.ofSeconds(5));
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

      assertThat(done.run().status()).isEqualTo(WorkflowStatus.TIMED_OUT);
      assertThat(elapsedMs).isLessThan(2200L);
      assertThat(node(done, "t").status()).isNotEqualTo(WorkflowNodeStatus.RUNNING);
      assertThat(node(done, "after").status()).isEqualTo(WorkflowNodeStatus.SKIPPED);
    }
  }

  @Test
  @DisplayName("D4 并行分支内部同样受硬截止约束，不等待忽略中断的分支自行结束")
  void timeoutInsideParallelBranchCutsOffHardDeadline() throws Exception {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    WorkflowAgentInvoker stubborn =
        call -> {
          long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3000L);
          while (System.nanoTime() < deadline) {
            try {
              Thread.sleep(50L);
            } catch (InterruptedException ignored) {
              // 模拟不响应中断的 Agent 调用。
            }
          }
          return new WorkflowAgentOutcome(
              true, false, GATE, null, "child-" + call.nodeId(), 0, 0, 0);
        };
    try (DefaultWorkflowEngine engine = engine(store, stubborn, null)) {
      engine.register("order", parallelAgentYaml(), true);
      long startedAt = System.nanoTime();
      WorkflowRunDetail startedRun =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "parallel-timeout", "{}", null, 1, null, true, null));
      String runId = startedRun.run().workflowRunId();

      WorkflowRunDetail done = awaitTerminal(engine, runId, Duration.ofSeconds(5));
      long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

      assertThat(done.run().status()).isEqualTo(WorkflowStatus.TIMED_OUT);
      assertThat(elapsedMs).isLessThan(2200L);
      assertThat(node(done, "b1").status()).isNotEqualTo(WorkflowNodeStatus.RUNNING);
      assertThat(node(done, "b2").status()).isNotEqualTo(WorkflowNodeStatus.RUNNING);
      assertThat(node(done, "after").status()).isEqualTo(WorkflowNodeStatus.SKIPPED);
    }
  }

  @Test
  @DisplayName("D4 进程重启后启动对账把遗留 RUNNING 收敛为 FAILED，并可 resume 续跑")
  void startupReconciliationAllowsResume() throws Exception {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    CountDownLatch entered = new CountDownLatch(1);
    WorkflowAgentInvoker blocking =
        call -> {
          call.bindChildRun().accept("wfc" + UUID.randomUUID().toString().replace("-", ""));
          entered.countDown();
          waitUntilCancelled(call);
          return new WorkflowAgentOutcome(false, true, null, "cancelled", null, 0, 0, 0);
        };
    String runId;
    try (DefaultWorkflowEngine first = engine(store, blocking, null)) {
      first.register("order", serialAgentYaml("restart-wf"), true);
      WorkflowRunDetail started =
          first.start(
              new WorkflowStartRequest(
                  "order", "fat", "restart-wf", "{}", null, null, null, true, null));
      runId = started.run().workflowRunId();
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
    }
    assertThat(store.findRun(runId).orElseThrow().status()).isEqualTo(WorkflowStatus.RUNNING);

    WorkflowAgentInvoker healthy =
        call ->
            new WorkflowAgentOutcome(true, false, GATE, null, "child-" + call.nodeId(), 0, 0, 0);
    try (DefaultWorkflowEngine second = engine(store, healthy, null)) {
      WorkflowRunDetail reconciled = second.getRun(runId);
      assertThat(reconciled.run().status()).isEqualTo(WorkflowStatus.FAILED);
      assertThat(reconciled.run().stopReason()).isEqualTo("RESTART_INTERRUPTED");
      assertThat(node(reconciled, "n1").status()).isEqualTo(WorkflowNodeStatus.FAILED);
      assertThat(node(reconciled, "n1").errorMessage()).isEqualTo("RESTART_INTERRUPTED");

      WorkflowRunDetail resumed = second.resume(runId);
      assertThat(resumed.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
    }
  }

  @Test
  @DisplayName("D4 无活动驱动线程的孤立 RUNNING 运行，cancel 直接落终态且随后可 resume")
  void cancelOrphanRunningRunTransitionsTerminal() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    WorkflowAgentInvoker healthy =
        call ->
            new WorkflowAgentOutcome(true, false, GATE, null, "child-" + call.nodeId(), 0, 0, 0);
    try (DefaultWorkflowEngine engine = engine(store, healthy, null)) {
      engine.register("order", serialAgentYaml("orphan-wf"), true);
      String runId = "wfr-orphan-1";
      Instant now = Instant.now();
      store.saveRun(
          new WorkflowRun(
              runId,
              "orphan-wf",
              1,
              "order",
              "fat",
              "trc-orphan",
              WorkflowStatus.RUNNING,
              null,
              "{}",
              null,
              null,
              null,
              null,
              0,
              0,
              0,
              0,
              now,
              null));

      WorkflowRunDetail cancelled = engine.cancel(runId);

      assertThat(cancelled.run().status()).isEqualTo(WorkflowStatus.CANCELLED);
      assertThat(cancelled.run().finishedAt()).isNotNull();
      WorkflowRunDetail resumed = engine.resume(runId);
      assertThat(resumed.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
    }
  }

  private static ToolExecutor executor(ToolCatalog catalog) {
    return new ToolExecutor(
        catalog,
        (sessionId, toolName, inputJson, resultJson, success, errorMessage, durationMs) -> {},
        new SensitiveDataSanitizer(List.of()),
        new ToolAuthorizationService.ToolAuthorizationServiceImpl(catalog));
  }

  private static DefaultWorkflowEngine engine(
      MemoryWorkflowStore store, WorkflowAgentInvoker agents, Set<String> allowedTools) {
    return new DefaultWorkflowEngine(
        store,
        new WorkflowDocuments(),
        validator(),
        null,
        agents,
        child -> {},
        null,
        null,
        null,
        Clock.systemUTC(),
        allowedTools == null ? DefaultWorkflowEngine.DEFAULT_ALLOWED_TOOLS : allowedTools);
  }

  private static WorkflowGraphValidator validator() {
    ProfileRegistry profiles =
        new ProfileRegistry() {
          @Override
          public boolean exists(String name) {
            return name != null && name.startsWith("qa-");
          }
        };
    return new WorkflowGraphValidator(profiles, QaSchemaCatalog.shared());
  }

  private static ToolCatalog catalog(QualityTool tool) {
    return new ToolCatalog() {
      @Override
      public List<QualityTool> toolsFor(Profile profile) {
        return List.of(tool);
      }

      @Override
      public QualityTool find(String name) {
        return tool.getName().equals(name) ? tool : null;
      }
    };
  }

  private static QualityTool tool(
      String name, java.util.function.Function<JsonNode, ToolResult> body) {
    return new QualityTool() {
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
        return "{}";
      }

      @Override
      public ToolResult execute(JsonNode input) {
        return body.apply(input);
      }
    };
  }

  private static WorkflowNodeExecution node(WorkflowRunDetail detail, String nodeId) {
    WorkflowNodeExecution latest = null;
    for (WorkflowNodeExecution execution : detail.nodeExecutions()) {
      if (nodeId.equals(execution.nodeId())) {
        latest = execution;
      }
    }
    if (latest == null) {
      throw new AssertionError("缺少节点 " + nodeId);
    }
    return latest;
  }

  private static void awaitTrue(AtomicBoolean flag, Duration timeout) throws Exception {
    Instant deadline = Instant.now().plus(timeout);
    while (!flag.get() && Instant.now().isBefore(deadline)) {
      Thread.sleep(10L);
    }
  }

  private static WorkflowRunDetail awaitTerminal(
      DefaultWorkflowEngine engine, String runId, Duration timeout) throws Exception {
    Instant deadline = Instant.now().plus(timeout);
    WorkflowRunDetail detail = engine.getRun(runId);
    while (Instant.now().isBefore(deadline) && !detail.run().status().terminal()) {
      Thread.sleep(20L);
      detail = engine.getRun(runId);
    }
    return detail;
  }

  private static void waitUntilCancelled(WorkflowAgentCall call) {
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

  private static String toolYaml(String name, String toolName) {
    return """
        name: %s
        version: 1
        entryNode: t
        nodes:
          - id: t
            type: DETERMINISTIC_TOOL_NODE
            toolName: %s
            toolArgsJson: '{}'
        """
        .formatted(name, toolName);
  }

  private static String toolThenAgentYaml() {
    return """
        name: tool-timeout
        version: 1
        entryNode: t
        nodes:
          - id: t
            type: DETERMINISTIC_TOOL_NODE
            toolName: shell
            toolArgsJson: '{}'
          - id: after
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.quality_gate.v1
            promptTemplate: after
        edges:
          - from: t
            to: after
        """;
  }

  private static String parallelAgentYaml() {
    return """
        name: parallel-timeout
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

  private static String serialAgentYaml(String name) {
    return """
        name: %s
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
        edges:
          - from: n1
            to: n2
        """
        .formatted(name);
  }
}

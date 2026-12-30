package com.qualityos.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import java.lang.reflect.Field;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 引擎按运行维护的内存控制句柄必须随终态释放。
 *
 * <p>{@code controls} 是引擎里唯一的按运行增长的容器，看门狗每 25 ms 遍历它。若终态运行不摘除，条数会随历史运行数线性增长：内存只增不减，
 * 且每轮扫描都要为早已结束的运行回查一次存储——这是一个长跑进程里最典型的一类无界增长。
 */
class WorkflowControlLifecycleTest {

  private static final String GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"ok\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";

  @Test
  @DisplayName("运行进入终态后，引擎不再为它保留内存控制句柄")
  void terminalRunsDoNotAccumulateControls() throws Exception {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    WorkflowAgentInvoker agents =
        call ->
            new WorkflowAgentOutcome(true, false, GATE, null, "child-" + call.nodeId(), 0, 0, 0);
    try (DefaultWorkflowEngine engine = engine(store, agents)) {
      engine.register("order", document("control-lifecycle"), true);
      for (int index = 0; index < 20; index++) {
        WorkflowRunDetail detail =
            engine.start(
                new WorkflowStartRequest(
                    "order", "fat", "control-lifecycle", "{}", null, null, null, false, null));
        assertThat(detail.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
      }

      assertThat(trackedControls(engine)).as("终态运行不得继续占用引擎的内存控制表").isLessThanOrEqualTo(1);
    }
  }

  @SuppressWarnings("unchecked")
  private static int trackedControls(DefaultWorkflowEngine engine) throws Exception {
    Field field = DefaultWorkflowEngine.class.getDeclaredField("controls");
    field.setAccessible(true);
    return ((Map<String, ?>) field.get(engine)).size();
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

  private static String document(String name) {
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
        """
        .formatted(name);
  }
}

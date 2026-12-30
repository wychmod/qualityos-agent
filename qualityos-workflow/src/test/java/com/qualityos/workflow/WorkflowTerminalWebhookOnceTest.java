package com.qualityos.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStore;
import com.qualityos.core.webhook.WebhookUrlValidator;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * H4：终态回调只投递一次，且取消与正常结束不得各写一条。
 *
 * <p>{@code finish()} 与 {@code terminateRun()} 都会写终态并入队回调。加上看门狗与取消路径后，同一个运行可能被多条路径同时收敛：
 * 只有真正把非终态写成终态的那一次允许入队，其余路径必须零写入、零投递。
 */
class WorkflowTerminalWebhookOnceTest {

  private static final String GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"ok\",\"blockers\":[],\"metrics\":{},\"evidenceRefs\":[]}";

  @AfterEach
  void clear() {
    com.qualityos.core.project.ProjectContextHolder.clear();
  }

  @Test
  @DisplayName("正常结束后重复 cancel：回调仍只有一条，终态不变")
  void completedRunCanceledAgainDoesNotEnqueueSecondWebhook() {
    MemoryWorkflowStore store = new MemoryWorkflowStore();
    RecordingWebhooks webhooks = new RecordingWebhooks();
    WorkflowAgentInvoker agents =
        call ->
            new WorkflowAgentOutcome(true, false, GATE, null, "child-" + call.nodeId(), 0, 0, 0);
    try (DefaultWorkflowEngine engine = engine(store, agents, webhooks)) {
      engine.register("order", singleNode("webhook-once"), true);
      WorkflowRunDetail done =
          engine.start(
              new WorkflowStartRequest(
                  "order",
                  "fat",
                  "webhook-once",
                  "{}",
                  null,
                  null,
                  "https://hooks.example.com/qos",
                  false,
                  null));

      assertThat(done.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
      assertThat(webhooks.enqueued()).as("成功终态各投递一次").hasSize(1);

      WorkflowRunDetail afterCancel = engine.cancel(done.run().workflowRunId());

      assertThat(afterCancel.run().status()).isEqualTo(WorkflowStatus.SUCCEEDED);
      assertThat(webhooks.enqueued()).as("已终态运行不得再投递回调").hasSize(1);
    }
  }

  private static DefaultWorkflowEngine engine(
      MemoryWorkflowStore store, WorkflowAgentInvoker agents, WebhookDeliveryStore webhooks) {
    ProfileRegistry profiles =
        new ProfileRegistry() {
          @Override
          public boolean exists(String name) {
            return name != null;
          }
        };
    WebhookUrlValidator validator = url -> {};
    return new DefaultWorkflowEngine(
        store,
        new WorkflowDocuments(),
        new WorkflowGraphValidator(profiles, QaSchemaCatalog.shared()),
        null,
        agents,
        child -> {},
        null,
        webhooks,
        validator,
        Clock.systemUTC());
  }

  private static String singleNode(String name) {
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

  private static final class RecordingWebhooks implements WebhookDeliveryStore {

    private final List<WebhookDelivery> rows = new CopyOnWriteArrayList<>();

    private List<WebhookDelivery> enqueued() {
      return rows;
    }

    /** 复刻生产 Outbox 的 {@code run_id} 唯一语义：同一运行只允许一条投递记录。 */
    @Override
    public boolean enqueue(WebhookDelivery delivery) {
      boolean exists = rows.stream().anyMatch(row -> row.runId().equals(delivery.runId()));
      if (exists) {
        return false;
      }
      rows.add(delivery);
      return true;
    }
  }
}

package com.qualityos.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowStore;
import com.qualityos.core.workflow.WorkflowValidationException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-Q07-01：非法图在落库前被拒绝，六份内置模板在不要求 Agent 已注册时可通过。 */
class WorkflowGraphValidatorTest {

  @Test
  @DisplayName("隐式环、无界重试、悬空节点、未知 Agent 和未知 Schema 都不落库")
  void rejectsInvalidGraphsBeforeSave() {
    CountingStore store = new CountingStore();
    try (DefaultWorkflowEngine engine = engine(store)) {
      assertThatThrownBy(() -> engine.register("order", cycle(), true))
          .isInstanceOf(WorkflowValidationException.class)
          .hasMessageContaining("环");
      assertThatThrownBy(() -> engine.register("order", unboundedRetry(), true))
          .isInstanceOf(WorkflowValidationException.class)
          .hasMessageContaining("retryEdges.maxAttempts 必须在 1..5");
      assertThatThrownBy(() -> engine.register("order", dangling(), true))
          .isInstanceOf(WorkflowValidationException.class)
          .hasMessageContaining("悬空节点");
      assertThatThrownBy(() -> engine.register("order", unknownAgent(), true))
          .isInstanceOf(WorkflowValidationException.class)
          .hasMessageContaining("未知 Agent");
      assertThatThrownBy(() -> engine.register("order", unknownSchema(), false))
          .isInstanceOf(WorkflowValidationException.class)
          .hasMessageContaining("未知 Schema");
      assertThat(store.definitionSaves).isZero();
      assertThat(store.delegate.listDefinitions("order")).isEmpty();
    }
  }

  @Test
  @DisplayName("六份内置模板在 checkAgentExists=false 时通过，并只安装一次")
  void builtinsValidateWithoutRegisteredAgents() {
    CountingStore store = new CountingStore();
    WorkflowDocuments documents = new WorkflowDocuments();
    WorkflowGraphValidator validator =
        new WorkflowGraphValidator(new ProfileRegistry(), QaSchemaCatalog.shared());
    BuiltinWorkflowCatalog catalog = new BuiltinWorkflowCatalog();
    for (String name : BuiltinWorkflowCatalog.NAMES) {
      WorkflowDefinition parsed = documents.parse("builtin", catalog.document(name), true);
      validator.validate(parsed, false);
    }
    try (DefaultWorkflowEngine engine = engine(store)) {
      catalog.install(engine, store);
      catalog.install(engine, store);
      assertThat(store.listDefinitions("builtin")).hasSize(BuiltinWorkflowCatalog.NAMES.size());
      assertThat(store.definitionSaves).isEqualTo(BuiltinWorkflowCatalog.NAMES.size());
    }
  }

  private static DefaultWorkflowEngine engine(CountingStore store) {
    return new DefaultWorkflowEngine(
        store,
        new WorkflowDocuments(),
        new WorkflowGraphValidator(new ProfileRegistry(), QaSchemaCatalog.shared()),
        null,
        null,
        null,
        null,
        null,
        null,
        Clock.systemUTC());
  }

  private static String cycle() {
    return """
        name: cycle
        version: 1
        entryNode: a
        nodes:
          - id: a
            type: DETERMINISTIC_TOOL_NODE
            toolName: shell
          - id: b
            type: DETERMINISTIC_TOOL_NODE
            toolName: shell
        edges:
          - from: a
            to: b
          - from: b
            to: a
        """;
  }

  private static String unboundedRetry() {
    return """
        name: unbounded
        version: 1
        entryNode: a
        nodes:
          - id: a
            type: DETERMINISTIC_TOOL_NODE
            toolName: shell
          - id: b
            type: DETERMINISTIC_TOOL_NODE
            toolName: shell
        retryEdges:
          - from: a
            to: b
            condition: "$.exitCode != 0"
            maxAttempts: 9
        """;
  }

  private static String dangling() {
    return """
        name: dangling
        version: 1
        entryNode: a
        nodes:
          - id: a
            type: DETERMINISTIC_TOOL_NODE
            toolName: shell
        edges:
          - from: a
            to: missing
        """;
  }

  private static String unknownAgent() {
    return """
        name: unknown-agent
        version: 1
        entryNode: a
        nodes:
          - id: a
            type: AGENT_NODE
            agentName: no-such-agent
            outputSchema: qa.quality_gate.v1
        """;
  }

  private static String unknownSchema() {
    return """
        name: unknown-schema
        version: 1
        entryNode: a
        nodes:
          - id: a
            type: AGENT_NODE
            agentName: qa-gate
            outputSchema: qa.not_real.v9
        """;
  }

  /** 记录定义写入次数，其余委托给内存存储。 */
  private static final class CountingStore implements WorkflowStore {

    private final MemoryWorkflowStore delegate = new MemoryWorkflowStore();
    private int definitionSaves;

    @Override
    public void saveDefinition(WorkflowDefinition definition) {
      definitionSaves = definitionSaves + 1;
      delegate.saveDefinition(definition);
    }

    @Override
    public Optional<WorkflowDefinition> findDefinition(String projectId, String name) {
      return delegate.findDefinition(projectId, name);
    }

    @Override
    public List<WorkflowDefinition> listDefinitions(String projectId) {
      return delegate.listDefinitions(projectId);
    }

    @Override
    public void saveRun(WorkflowRun run) {
      delegate.saveRun(run);
    }

    @Override
    public Optional<WorkflowRun> findRun(String workflowRunId) {
      return delegate.findRun(workflowRunId);
    }

    @Override
    public List<WorkflowRun> listRuns(
        String projectId, String env, String status, String workflowName, int limit) {
      return delegate.listRuns(projectId, env, status, workflowName, limit);
    }

    @Override
    public List<WorkflowRun> listNonTerminalRuns() {
      return delegate.listNonTerminalRuns();
    }

    @Override
    public void saveNodeExecution(WorkflowNodeExecution execution) {
      delegate.saveNodeExecution(execution);
    }

    @Override
    public List<WorkflowNodeExecution> listNodeExecutions(String workflowRunId) {
      return delegate.listNodeExecutions(workflowRunId);
    }
  }
}

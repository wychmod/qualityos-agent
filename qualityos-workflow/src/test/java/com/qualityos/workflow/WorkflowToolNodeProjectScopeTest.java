package com.qualityos.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutionAttributes;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStore;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * TC-Q02-08：工作流节点必须按工作流自身的 {@code (projectId, env)} 执行。
 *
 * <p>PRD-Q02 要求项目/环境隔离覆盖「工作流节点」。工具节点里的沙箱校验、审计打标与 MCP 可见性都从 {@link ProjectContextHolder}
 * 取当前作用域；若引擎只在 {@code WorkflowRun} 行上记录作用域、执行期不打开， 节点就会按调用线程的默认 {@code default/local}
 * 求值——跨环境写规则与跨项目工具都可能被放行。
 */
class WorkflowToolNodeProjectScopeTest {

  private final AtomicReference<ProjectContext> observed = new AtomicReference<>();

  @AfterEach
  void clear() {
    ProjectContextHolder.clear();
  }

  @Test
  @DisplayName("TC-Q02-08 工具节点执行期活动作用域必须是工作流声明的 (order, fat)")
  void toolNodeRunsUnderWorkflowProjectScope() {
    WorkflowStore store = new MemoryWorkflowStore();
    QualityTool probe =
        new QualityTool() {
          @Override
          public String getName() {
            return "probe_tool";
          }

          @Override
          public String getDescription() {
            return "probe";
          }

          @Override
          public String getInputSchema() {
            return "{}";
          }

          @Override
          public ToolExecutionAttributes executionAttributes() {
            return ToolExecutionAttributes.READ_ONLY_PARALLEL;
          }

          @Override
          public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
            observed.set(ProjectContextHolder.current());
            return ToolResult.success("{\"ok\":true}");
          }
        };
    ToolCatalog catalog =
        new ToolCatalog() {
          @Override
          public List<QualityTool> toolsFor(Profile profile) {
            return List.of(probe);
          }

          @Override
          public QualityTool find(String name) {
            return "probe_tool".equals(name) ? probe : null;
          }
        };
    ToolExecutor executor =
        new ToolExecutor(
            catalog, (a, b, c, d, e, f, g) -> {}, new SensitiveDataSanitizer(List.of()));

    try (DefaultWorkflowEngine engine =
        new DefaultWorkflowEngine(
            store,
            new WorkflowDocuments(),
            new WorkflowGraphValidator(new ProfileRegistry(), QaSchemaCatalog.shared()),
            executor,
            null,
            null,
            null,
            null,
            null,
            Clock.systemUTC())) {
      engine.register("order", document(), false);
      WorkflowRunDetail detail =
          engine.start(
              new WorkflowStartRequest(
                  "order", "fat", "probe", "{}", null, null, null, false, null));
      assertThat(detail.run().projectId()).isEqualTo("order");
      assertThat(detail.run().env()).isEqualTo("fat");
      WorkflowNodeExecution node = detail.nodeExecutions().get(0);
      assertThat(node.status().name()).isEqualTo("SUCCEEDED");
    }

    assertThat(observed.get())
        .as("节点执行期活动作用域必须等于工作流声明的 (order, fat)")
        .isEqualTo(new ProjectContext("order", "fat"));
  }

  private static String document() {
    return """
        name: probe
        version: 1
        entryNode: a
        nodes:
          - id: a
            type: DETERMINISTIC_TOOL_NODE
            toolName: probe_tool
        """;
  }

  private static final class MemoryWorkflowStore implements WorkflowStore {
    private final Map<String, WorkflowDefinition> definitions = new ConcurrentHashMap<>();
    private final Map<String, WorkflowRun> runs = new ConcurrentHashMap<>();
    private final Map<String, WorkflowNodeExecution> nodes = new ConcurrentHashMap<>();

    @Override
    public void saveDefinition(WorkflowDefinition definition) {
      definitions.put(definition.projectId() + "/" + definition.name(), definition);
    }

    @Override
    public Optional<WorkflowDefinition> findDefinition(String projectId, String name) {
      return Optional.ofNullable(definitions.get(projectId + "/" + name));
    }

    @Override
    public List<WorkflowDefinition> listDefinitions(String projectId) {
      return definitions.values().stream()
          .filter(definition -> definition.projectId().equals(projectId))
          .toList();
    }

    @Override
    public void saveRun(WorkflowRun run) {
      runs.put(run.workflowRunId(), run);
    }

    @Override
    public Optional<WorkflowRun> findRun(String workflowRunId) {
      return Optional.ofNullable(runs.get(workflowRunId));
    }

    @Override
    public List<WorkflowRun> listRuns(
        String projectId, String env, String status, String workflowName, int limit) {
      return runs.values().stream()
          .filter(run -> run.projectId().equals(projectId) && run.env().equals(env))
          .toList();
    }

    @Override
    public List<WorkflowRun> listNonTerminalRuns() {
      return runs.values().stream().filter(run -> !run.status().terminal()).toList();
    }

    @Override
    public void saveNodeExecution(WorkflowNodeExecution execution) {
      nodes.put(execution.executionId(), execution);
    }

    @Override
    public List<WorkflowNodeExecution> listNodeExecutions(String workflowRunId) {
      return nodes.values().stream()
          .filter(execution -> execution.workflowRunId().equals(workflowRunId))
          .toList();
    }
  }
}

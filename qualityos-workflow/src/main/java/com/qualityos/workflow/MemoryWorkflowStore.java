package com.qualityos.workflow;

import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** 进程内工作流存储。引导测试与不启 JPA 的引擎测试使用它，查找顺序与 {@code JpaWorkflowStore} 相同。 */
public final class MemoryWorkflowStore implements WorkflowStore {

  private static final int DEFAULT_LIMIT = 50;

  private final ConcurrentHashMap<String, WorkflowDefinition> definitions =
      new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, WorkflowRun> runs = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, WorkflowNodeExecution> executions =
      new ConcurrentHashMap<>();

  @Override
  public void saveDefinition(WorkflowDefinition definition) {
    definitions.put(definition.id(), definition);
  }

  @Override
  public Optional<WorkflowDefinition> findDefinition(String projectId, String name) {
    WorkflowDefinition owned = highest(projectId, name);
    if (owned != null) {
      return Optional.of(owned);
    }
    WorkflowDefinition builtin = highest(WorkflowDocuments.BUILTIN_PROJECT, name);
    if (builtin == null) {
      return Optional.empty();
    }
    return Optional.of(builtin);
  }

  @Override
  public List<WorkflowDefinition> listDefinitions(String projectId) {
    List<WorkflowDefinition> visible = new ArrayList<>();
    for (WorkflowDefinition definition : definitions.values()) {
      if (definition.builtin() || definition.projectId().equals(projectId)) {
        visible.add(definition);
      }
    }
    visible.sort(
        Comparator.comparing(WorkflowDefinition::name).thenComparingInt(d -> -d.version()));
    return List.copyOf(visible);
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
    int capped = limit < 1 ? DEFAULT_LIMIT : limit;
    List<WorkflowRun> matched = new ArrayList<>();
    for (WorkflowRun run : runs.values()) {
      if (!run.projectId().equals(projectId) || !run.env().equals(env)) {
        continue;
      }
      if (status != null && !status.equals(run.status().name())) {
        continue;
      }
      if (workflowName != null && !workflowName.equals(run.workflowName())) {
        continue;
      }
      matched.add(run);
    }
    matched.sort(Comparator.comparing(WorkflowRun::startedAt).reversed());
    if (matched.size() > capped) {
      return List.copyOf(matched.subList(0, capped));
    }
    return List.copyOf(matched);
  }

  @Override
  public List<WorkflowRun> listNonTerminalRuns() {
    List<WorkflowRun> active = new ArrayList<>();
    for (WorkflowRun run : runs.values()) {
      if (!run.status().terminal()) {
        active.add(run);
      }
    }
    active.sort(Comparator.comparing(WorkflowRun::startedAt));
    return List.copyOf(active);
  }

  @Override
  public void saveNodeExecution(WorkflowNodeExecution execution) {
    executions.put(execution.executionId(), execution);
  }

  @Override
  public List<WorkflowNodeExecution> listNodeExecutions(String workflowRunId) {
    List<WorkflowNodeExecution> matched = new ArrayList<>();
    for (WorkflowNodeExecution execution : executions.values()) {
      if (workflowRunId.equals(execution.workflowRunId())) {
        matched.add(execution);
      }
    }
    matched.sort(
        Comparator.comparing(WorkflowNodeExecution::startedAt)
            .thenComparingInt(WorkflowNodeExecution::attempt));
    return List.copyOf(matched);
  }

  private WorkflowDefinition highest(String projectId, String name) {
    WorkflowDefinition best = null;
    for (WorkflowDefinition definition : definitions.values()) {
      if (!definition.projectId().equals(projectId) || !definition.name().equals(name)) {
        continue;
      }
      if (best == null || definition.version() > best.version()) {
        best = definition;
      }
    }
    return best;
  }
}

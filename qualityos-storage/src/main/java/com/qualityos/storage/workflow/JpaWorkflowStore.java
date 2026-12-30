package com.qualityos.storage.workflow;

import com.qualityos.core.workflow.WorkflowBudget;
import com.qualityos.core.workflow.WorkflowDefinition;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNodeStatus;
import com.qualityos.core.workflow.WorkflowNodeType;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowStatus;
import com.qualityos.core.workflow.WorkflowStore;
import com.qualityos.core.workflow.WorkflowVars;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** {@link WorkflowStore} 的 JPA 实现。图结构由引擎按 YAML 再解析，本类只保存行。 */
@Repository
/** 不能声明为 final：Spring Boot 用 CGLIB 为 {@code @Transactional} 生成子类。 */
public class JpaWorkflowStore implements WorkflowStore {

  /** 内置模板共用的项目标识。它不是活动 ProjectContext，只用于定义表。 */
  public static final String BUILTIN_PROJECT = "builtin";

  private static final int DEFAULT_LIMIT = 50;

  private final WorkflowDefinitionRepository definitions;
  private final WorkflowRunRepository runs;
  private final WorkflowNodeExecutionRepository nodes;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：三个仓库是注入的共享协作者，本类不返回它们、也不暴露其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public JpaWorkflowStore(
      WorkflowDefinitionRepository definitions,
      WorkflowRunRepository runs,
      WorkflowNodeExecutionRepository nodes) {
    this.definitions = definitions;
    this.runs = runs;
    this.nodes = nodes;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void saveDefinition(WorkflowDefinition definition) {
    WorkflowDefinitionEntity entity =
        definitions.findById(definition.id()).orElseGet(WorkflowDefinitionEntity::new);
    entity.setId(definition.id());
    entity.setProjectId(definition.builtin() ? BUILTIN_PROJECT : definition.projectId());
    entity.setName(definition.name());
    entity.setVersion(definition.version());
    entity.setDefinitionYaml(definition.definitionYaml());
    entity.setBuiltin(definition.builtin());
    entity.setCreatedAt(definition.createdAt());
    entity.setUpdatedAt(definition.updatedAt());
    definitions.save(entity);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<WorkflowDefinition> findDefinition(String projectId, String name) {
    List<WorkflowDefinitionEntity> owned = definitions.findByProjectAndName(projectId, name);
    if (!owned.isEmpty()) {
      return Optional.of(toDefinition(owned.get(0)));
    }
    List<WorkflowDefinitionEntity> builtin =
        definitions.findByProjectAndName(BUILTIN_PROJECT, name);
    if (builtin.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(toDefinition(builtin.get(0)));
  }

  @Override
  @Transactional(readOnly = true)
  public List<WorkflowDefinition> listDefinitions(String projectId) {
    List<WorkflowDefinition> listed = new ArrayList<>();
    for (WorkflowDefinitionEntity entity : definitions.listVisible(projectId)) {
      listed.add(toDefinition(entity));
    }
    return List.copyOf(listed);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void saveRun(WorkflowRun run) {
    WorkflowRunEntity entity = runs.findById(run.workflowRunId()).orElseGet(WorkflowRunEntity::new);
    entity.setWorkflowRunId(run.workflowRunId());
    entity.setWorkflowName(run.workflowName());
    entity.setWorkflowVersion(run.workflowVersion());
    entity.setProjectId(run.projectId());
    entity.setEnv(run.env());
    entity.setTraceId(run.traceId());
    entity.setStatus(run.status().name());
    entity.setStopReason(clip(run.stopReason()));
    entity.setVarsJson(WorkflowVars.withResumeCount(run.varsJson(), run.resumeCount()));
    entity.setOutputJson(run.outputJson());
    entity.setCallbackUrl(run.callbackUrl());
    entity.setMaxTotalTokens(run.maxTotalTokens());
    entity.setMaxTimeoutSeconds(run.maxTimeoutSeconds());
    entity.setPromptTokens(run.promptTokens());
    entity.setCompletionTokens(run.completionTokens());
    entity.setCacheReadTokens(run.cacheReadTokens());
    entity.setStartedAt(run.startedAt());
    entity.setFinishedAt(run.finishedAt());
    runs.save(entity);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<WorkflowRun> findRun(String workflowRunId) {
    return runs.findById(workflowRunId).map(JpaWorkflowStore::toRun);
  }

  @Override
  @Transactional(readOnly = true)
  public List<WorkflowRun> listRuns(
      String projectId, String env, String status, String workflowName, int limit) {
    int size = limit < 1 ? DEFAULT_LIMIT : limit;
    List<WorkflowRun> listed = new ArrayList<>();
    for (WorkflowRunEntity entity :
        runs.listScoped(
            projectId,
            env,
            blankToNull(status),
            blankToNull(workflowName),
            PageRequest.of(0, size))) {
      listed.add(toRun(entity));
    }
    return List.copyOf(listed);
  }

  @Override
  @Transactional(readOnly = true)
  public List<WorkflowRun> listNonTerminalRuns() {
    List<WorkflowRun> active = new ArrayList<>();
    for (WorkflowRunEntity entity :
        runs.findByStatusIn(
            List.of(WorkflowStatus.PENDING.name(), WorkflowStatus.RUNNING.name()))) {
      active.add(toRun(entity));
    }
    return List.copyOf(active);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void saveNodeExecution(WorkflowNodeExecution execution) {
    WorkflowNodeExecutionEntity entity =
        nodes.findById(execution.executionId()).orElseGet(WorkflowNodeExecutionEntity::new);
    entity.setExecutionId(execution.executionId());
    entity.setWorkflowRunId(execution.workflowRunId());
    entity.setNodeId(execution.nodeId());
    entity.setNodeType(execution.nodeType().name());
    entity.setAttempt(execution.attempt());
    entity.setStatus(execution.status().name());
    entity.setChildRunId(execution.childRunId());
    entity.setInputJson(execution.inputJson());
    entity.setOutputJson(execution.outputJson());
    entity.setErrorMessage(execution.errorMessage());
    entity.setPromptTokens(execution.promptTokens());
    entity.setCompletionTokens(execution.completionTokens());
    entity.setCacheReadTokens(execution.cacheReadTokens());
    entity.setDurationMs(execution.durationMs());
    entity.setStartedAt(execution.startedAt());
    entity.setFinishedAt(execution.finishedAt());
    nodes.save(entity);
  }

  @Override
  @Transactional(readOnly = true)
  public List<WorkflowNodeExecution> listNodeExecutions(String workflowRunId) {
    List<WorkflowNodeExecution> listed = new ArrayList<>();
    for (WorkflowNodeExecutionEntity entity :
        nodes.findByWorkflowRunIdOrderByStartedAtAscAttemptAsc(workflowRunId)) {
      listed.add(toNode(entity));
    }
    return List.copyOf(listed);
  }

  private static WorkflowDefinition toDefinition(WorkflowDefinitionEntity entity) {
    return new WorkflowDefinition(
        entity.getId(),
        entity.isBuiltin() ? BUILTIN_PROJECT : entity.getProjectId(),
        entity.getName(),
        entity.getVersion(),
        entity.getDefinitionYaml(),
        entity.isBuiltin(),
        null,
        WorkflowBudget.unlimited(),
        List.of(),
        List.of(),
        List.of(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static WorkflowRun toRun(WorkflowRunEntity entity) {
    return new WorkflowRun(
        entity.getWorkflowRunId(),
        entity.getWorkflowName(),
        entity.getWorkflowVersion(),
        entity.getProjectId(),
        entity.getEnv(),
        entity.getTraceId(),
        WorkflowStatus.valueOf(entity.getStatus()),
        entity.getStopReason(),
        entity.getVarsJson(),
        entity.getOutputJson(),
        entity.getCallbackUrl(),
        entity.getMaxTotalTokens(),
        entity.getMaxTimeoutSeconds(),
        entity.getPromptTokens(),
        entity.getCompletionTokens(),
        entity.getCacheReadTokens(),
        WorkflowVars.resumeCount(entity.getVarsJson()),
        entity.getStartedAt(),
        entity.getFinishedAt());
  }

  private static WorkflowNodeExecution toNode(WorkflowNodeExecutionEntity entity) {
    return new WorkflowNodeExecution(
        entity.getExecutionId(),
        entity.getWorkflowRunId(),
        entity.getNodeId(),
        WorkflowNodeType.valueOf(entity.getNodeType()),
        entity.getAttempt(),
        WorkflowNodeStatus.valueOf(entity.getStatus()),
        entity.getChildRunId(),
        entity.getInputJson(),
        entity.getOutputJson(),
        entity.getErrorMessage(),
        entity.getPromptTokens(),
        entity.getCompletionTokens(),
        entity.getCacheReadTokens(),
        entity.getDurationMs(),
        entity.getStartedAt(),
        entity.getFinishedAt());
  }

  private static String blankToNull(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    return value;
  }

  /** stop_reason 列宽 64。超长时截断，避免一次长诊断把整次保存打失败。 */
  private static String clip(String value) {
    if (value == null) {
      return null;
    }
    int limit = 64;
    if (value.length() <= limit) {
      return value;
    }
    return value.substring(0, limit);
  }
}

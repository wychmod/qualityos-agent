package com.qualityos.core.workflow;

import java.util.List;
import java.util.Optional;

/** 工作流定义、运行与节点轨迹的持久化端口。 */
public interface WorkflowStore {

  void saveDefinition(WorkflowDefinition definition);

  Optional<WorkflowDefinition> findDefinition(String projectId, String name);

  List<WorkflowDefinition> listDefinitions(String projectId);

  void saveRun(WorkflowRun run);

  Optional<WorkflowRun> findRun(String workflowRunId);

  List<WorkflowRun> listRuns(
      String projectId, String env, String status, String workflowName, int limit);

  /** 列出所有尚未终态的 Run（PENDING/RUNNING），供启动对账与看门狗收敛进程重启遗留的运行。 */
  List<WorkflowRun> listNonTerminalRuns();

  void saveNodeExecution(WorkflowNodeExecution execution);

  List<WorkflowNodeExecution> listNodeExecutions(String workflowRunId);
}

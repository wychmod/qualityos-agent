package com.qualityos.storage.workflow;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** workflow_node_executions 仓库。 */
public interface WorkflowNodeExecutionRepository
    extends JpaRepository<WorkflowNodeExecutionEntity, String> {

  List<WorkflowNodeExecutionEntity> findByWorkflowRunIdOrderByStartedAtAscAttemptAsc(
      String workflowRunId);
}

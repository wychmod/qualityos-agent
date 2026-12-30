package com.qualityos.storage.workflow;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** workflow_runs 仓库。 */
public interface WorkflowRunRepository extends JpaRepository<WorkflowRunEntity, String> {

  @Query(
      "select r from WorkflowRunEntity r where r.projectId = :projectId and r.env = :env "
          + "and (:status is null or r.status = :status) "
          + "and (:workflowName is null or r.workflowName = :workflowName) "
          + "order by r.startedAt desc")
  List<WorkflowRunEntity> listScoped(
      @Param("projectId") String projectId,
      @Param("env") String env,
      @Param("status") String status,
      @Param("workflowName") String workflowName,
      Pageable pageable);

  List<WorkflowRunEntity> findByStatusIn(java.util.Collection<String> statuses);
}

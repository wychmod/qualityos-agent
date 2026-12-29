package com.qualityos.storage.workflow;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** workflow_definitions 仓库。 */
public interface WorkflowDefinitionRepository
    extends JpaRepository<WorkflowDefinitionEntity, String> {

  @Query(
      "select d from WorkflowDefinitionEntity d "
          + "where d.projectId = :projectId and d.name = :name "
          + "order by d.version desc")
  List<WorkflowDefinitionEntity> findByProjectAndName(
      @Param("projectId") String projectId, @Param("name") String name);

  @Query(
      "select d from WorkflowDefinitionEntity d "
          + "where d.builtin = true or d.projectId = :projectId "
          + "order by d.name asc, d.version desc")
  List<WorkflowDefinitionEntity> listVisible(@Param("projectId") String projectId);

  Optional<WorkflowDefinitionEntity> findByProjectIdAndNameAndVersion(
      String projectId, String name, int version);
}

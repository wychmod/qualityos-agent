package com.qualityos.storage.workflow;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** workflow_definitions 行。图结构只存在 definition_yaml 里。 */
@Entity
@Table(name = "workflow_definitions")
public class WorkflowDefinitionEntity {

  @Id
  @Column(name = "id", length = 64)
  private String id;

  @Column(name = "project_id", nullable = false, length = 64)
  private String projectId;

  @Column(name = "name", nullable = false, length = 128)
  private String name;

  @Column(name = "version", nullable = false)
  private int version;

  @Column(name = "definition_yaml", nullable = false)
  private String definitionYaml;

  @Column(name = "builtin", nullable = false)
  private boolean builtin;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected WorkflowDefinitionEntity() {}

  String getId() {
    return id;
  }

  void setId(String id) {
    this.id = id;
  }

  String getProjectId() {
    return projectId;
  }

  void setProjectId(String projectId) {
    this.projectId = projectId;
  }

  String getName() {
    return name;
  }

  void setName(String name) {
    this.name = name;
  }

  int getVersion() {
    return version;
  }

  void setVersion(int version) {
    this.version = version;
  }

  String getDefinitionYaml() {
    return definitionYaml;
  }

  void setDefinitionYaml(String definitionYaml) {
    this.definitionYaml = definitionYaml;
  }

  boolean isBuiltin() {
    return builtin;
  }

  void setBuiltin(boolean builtin) {
    this.builtin = builtin;
  }

  Instant getCreatedAt() {
    return createdAt;
  }

  void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }

  Instant getUpdatedAt() {
    return updatedAt;
  }

  void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}

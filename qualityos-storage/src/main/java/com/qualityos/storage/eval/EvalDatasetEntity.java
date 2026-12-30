package com.qualityos.storage.eval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** eval_datasets 行。 */
@Entity
@Table(name = "eval_datasets")
public class EvalDatasetEntity {

  @Id
  @Column(name = "dataset_id", length = 64)
  private String datasetId;

  @Column(name = "project_id", nullable = false, length = 64)
  private String projectId;

  @Column(name = "name", nullable = false, length = 128)
  private String name;

  @Column(name = "version", nullable = false, length = 64)
  private String version;

  @Column(name = "task_type", nullable = false, length = 32)
  private String taskType;

  @Column(name = "description")
  private String description;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected EvalDatasetEntity() {}

  String getDatasetId() {
    return datasetId;
  }

  void setDatasetId(String datasetId) {
    this.datasetId = datasetId;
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

  String getVersion() {
    return version;
  }

  void setVersion(String version) {
    this.version = version;
  }

  String getTaskType() {
    return taskType;
  }

  void setTaskType(String taskType) {
    this.taskType = taskType;
  }

  String getDescription() {
    return description;
  }

  void setDescription(String description) {
    this.description = description;
  }

  Instant getCreatedAt() {
    return createdAt;
  }

  void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }
}

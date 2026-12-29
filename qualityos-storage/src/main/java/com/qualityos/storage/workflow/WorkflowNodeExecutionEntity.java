package com.qualityos.storage.workflow;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** workflow_node_executions 行。 */
@Entity
@Table(name = "workflow_node_executions")
public class WorkflowNodeExecutionEntity {

  @Id
  @Column(name = "execution_id", length = 64)
  private String executionId;

  @Column(name = "workflow_run_id", nullable = false, length = 64)
  private String workflowRunId;

  @Column(name = "node_id", nullable = false, length = 128)
  private String nodeId;

  @Column(name = "node_type", nullable = false, length = 32)
  private String nodeType;

  @Column(name = "attempt", nullable = false)
  private int attempt;

  @Column(name = "status", nullable = false, length = 32)
  private String status;

  @Column(name = "child_run_id", length = 64)
  private String childRunId;

  @Column(name = "input_json")
  private String inputJson;

  @Column(name = "output_json")
  private String outputJson;

  @Column(name = "error_message")
  private String errorMessage;

  @Column(name = "prompt_tokens", nullable = false)
  private int promptTokens;

  @Column(name = "completion_tokens", nullable = false)
  private int completionTokens;

  @Column(name = "cache_read_tokens", nullable = false)
  private int cacheReadTokens;

  @Column(name = "duration_ms", nullable = false)
  private long durationMs;

  @Column(name = "started_at", nullable = false)
  private Instant startedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  protected WorkflowNodeExecutionEntity() {}

  String getExecutionId() {
    return executionId;
  }

  void setExecutionId(String executionId) {
    this.executionId = executionId;
  }

  String getWorkflowRunId() {
    return workflowRunId;
  }

  void setWorkflowRunId(String workflowRunId) {
    this.workflowRunId = workflowRunId;
  }

  String getNodeId() {
    return nodeId;
  }

  void setNodeId(String nodeId) {
    this.nodeId = nodeId;
  }

  String getNodeType() {
    return nodeType;
  }

  void setNodeType(String nodeType) {
    this.nodeType = nodeType;
  }

  int getAttempt() {
    return attempt;
  }

  void setAttempt(int attempt) {
    this.attempt = attempt;
  }

  String getStatus() {
    return status;
  }

  void setStatus(String status) {
    this.status = status;
  }

  String getChildRunId() {
    return childRunId;
  }

  void setChildRunId(String childRunId) {
    this.childRunId = childRunId;
  }

  String getInputJson() {
    return inputJson;
  }

  void setInputJson(String inputJson) {
    this.inputJson = inputJson;
  }

  String getOutputJson() {
    return outputJson;
  }

  void setOutputJson(String outputJson) {
    this.outputJson = outputJson;
  }

  String getErrorMessage() {
    return errorMessage;
  }

  void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }

  int getPromptTokens() {
    return promptTokens;
  }

  void setPromptTokens(int promptTokens) {
    this.promptTokens = promptTokens;
  }

  int getCompletionTokens() {
    return completionTokens;
  }

  void setCompletionTokens(int completionTokens) {
    this.completionTokens = completionTokens;
  }

  int getCacheReadTokens() {
    return cacheReadTokens;
  }

  void setCacheReadTokens(int cacheReadTokens) {
    this.cacheReadTokens = cacheReadTokens;
  }

  long getDurationMs() {
    return durationMs;
  }

  void setDurationMs(long durationMs) {
    this.durationMs = durationMs;
  }

  Instant getStartedAt() {
    return startedAt;
  }

  void setStartedAt(Instant startedAt) {
    this.startedAt = startedAt;
  }

  Instant getFinishedAt() {
    return finishedAt;
  }

  void setFinishedAt(Instant finishedAt) {
    this.finishedAt = finishedAt;
  }
}

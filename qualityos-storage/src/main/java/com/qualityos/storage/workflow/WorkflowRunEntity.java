package com.qualityos.storage.workflow;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** workflow_runs 行。 */
@Entity
@Table(name = "workflow_runs")
public class WorkflowRunEntity {

  @Id
  @Column(name = "workflow_run_id", length = 64)
  private String workflowRunId;

  @Column(name = "workflow_name", nullable = false, length = 128)
  private String workflowName;

  @Column(name = "workflow_version", nullable = false)
  private int workflowVersion;

  @Column(name = "project_id", nullable = false, length = 64)
  private String projectId;

  @Column(name = "env", nullable = false, length = 32)
  private String env;

  @Column(name = "trace_id", nullable = false, length = 64)
  private String traceId;

  @Column(name = "status", nullable = false, length = 32)
  private String status;

  @Column(name = "stop_reason", length = 64)
  private String stopReason;

  @Column(name = "vars_json")
  private String varsJson;

  @Column(name = "output_json")
  private String outputJson;

  @Column(name = "callback_url")
  private String callbackUrl;

  @Column(name = "max_total_tokens")
  private Integer maxTotalTokens;

  @Column(name = "max_timeout_sec")
  private Integer maxTimeoutSeconds;

  @Column(name = "prompt_tokens", nullable = false)
  private int promptTokens;

  @Column(name = "completion_tokens", nullable = false)
  private int completionTokens;

  @Column(name = "cache_read_tokens", nullable = false)
  private int cacheReadTokens;

  @Column(name = "started_at", nullable = false)
  private Instant startedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  protected WorkflowRunEntity() {}

  String getWorkflowRunId() {
    return workflowRunId;
  }

  void setWorkflowRunId(String workflowRunId) {
    this.workflowRunId = workflowRunId;
  }

  String getWorkflowName() {
    return workflowName;
  }

  void setWorkflowName(String workflowName) {
    this.workflowName = workflowName;
  }

  int getWorkflowVersion() {
    return workflowVersion;
  }

  void setWorkflowVersion(int workflowVersion) {
    this.workflowVersion = workflowVersion;
  }

  String getProjectId() {
    return projectId;
  }

  void setProjectId(String projectId) {
    this.projectId = projectId;
  }

  String getEnv() {
    return env;
  }

  void setEnv(String env) {
    this.env = env;
  }

  String getTraceId() {
    return traceId;
  }

  void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  String getStatus() {
    return status;
  }

  void setStatus(String status) {
    this.status = status;
  }

  String getStopReason() {
    return stopReason;
  }

  void setStopReason(String stopReason) {
    this.stopReason = stopReason;
  }

  String getVarsJson() {
    return varsJson;
  }

  void setVarsJson(String varsJson) {
    this.varsJson = varsJson;
  }

  String getOutputJson() {
    return outputJson;
  }

  void setOutputJson(String outputJson) {
    this.outputJson = outputJson;
  }

  String getCallbackUrl() {
    return callbackUrl;
  }

  void setCallbackUrl(String callbackUrl) {
    this.callbackUrl = callbackUrl;
  }

  Integer getMaxTotalTokens() {
    return maxTotalTokens;
  }

  void setMaxTotalTokens(Integer maxTotalTokens) {
    this.maxTotalTokens = maxTotalTokens;
  }

  Integer getMaxTimeoutSeconds() {
    return maxTimeoutSeconds;
  }

  void setMaxTimeoutSeconds(Integer maxTimeoutSeconds) {
    this.maxTimeoutSeconds = maxTimeoutSeconds;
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

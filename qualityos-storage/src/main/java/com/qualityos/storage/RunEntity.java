package com.qualityos.storage;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/** runs 表映射。主键由运行时生成，不是自增。 */
@Entity
@Table(name = "runs")
public class RunEntity implements Persistable<String> {

  @Transient private boolean insertPending;

  @Id
  @Column(name = "run_id", nullable = false, length = 64)
  private String runId;

  @Column(name = "session_id", nullable = false)
  private String sessionId;

  @Column(name = "parent_run_id")
  private String parentRunId;

  @Column(name = "profile_name", nullable = false)
  private String profileName;

  @Column(name = "entry_point", nullable = false, length = 32)
  private String entryPoint;

  @Column(name = "mode", nullable = false, length = 16)
  private String mode;

  @Column(name = "owner_principal_id")
  private String ownerPrincipalId;

  @Column(name = "trace_id")
  private String traceId;

  @Column(name = "status", nullable = false, length = 24)
  private String status;

  @Column(name = "terminal_reason")
  private String terminalReason;

  @Column(name = "error_message")
  private String errorMessage;

  @Column(name = "partial_output_incomplete", nullable = false)
  private boolean partialOutputIncomplete;

  @Column(name = "last_seq", nullable = false)
  private long lastSeq;

  @Column(name = "accepted_at", nullable = false)
  private Instant acceptedAt;

  @Column(name = "started_at")
  private Instant startedAt;

  @Column(name = "deadline_at", nullable = false)
  private Instant deadlineAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "waiting_request_id", length = 128)
  private String waitingRequestId;

  @Column(name = "suspended_state_json")
  private String suspendedStateJson;

  @Column(name = "project_id", nullable = false, length = 64)
  private String projectId;

  @Column(name = "env", nullable = false, length = 64)
  private String env;

  // ---------- PRD-Q05：异步长运行 / 心跳 / 回调（Flyway V27） ----------

  @Column(name = "idempotency_key", length = 128)
  private String idempotencyKey;

  @Column(name = "request_hash", length = 64)
  private String requestHash;

  @Column(name = "callback_url")
  private String callbackUrl;

  /** 受理期校验过的 {@code X-Callback-*} 头（JSON 对象原文）。 */
  @Column(name = "callback_headers_json")
  private String callbackHeadersJson;

  @Column(name = "external_ref", length = 255)
  private String externalRef;

  @Column(name = "heartbeat_at")
  private Instant heartbeatAt;

  @Column(name = "timeout_seconds", nullable = false)
  private int timeoutSeconds;

  @Column(name = "max_iterations", nullable = false)
  private int maxIterations;

  protected RunEntity() {}

  @PrePersist
  void fillProjectScope() {
    ProjectContext ctx = ProjectContextHolder.current();
    if (projectId == null || projectId.isBlank()) {
      projectId = ctx.projectId();
    }
    if (env == null || env.isBlank()) {
      env = ctx.env();
    }
  }

  public void insertAsNew() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return runId;
  }

  @Override
  public boolean isNew() {
    return insertPending;
  }

  @PostPersist
  @PostLoad
  void clearInsertPending() {
    this.insertPending = false;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public String getParentRunId() {
    return parentRunId;
  }

  public void setParentRunId(String parentRunId) {
    this.parentRunId = parentRunId;
  }

  public String getProfileName() {
    return profileName;
  }

  public void setProfileName(String profileName) {
    this.profileName = profileName;
  }

  public String getEntryPoint() {
    return entryPoint;
  }

  public void setEntryPoint(String entryPoint) {
    this.entryPoint = entryPoint;
  }

  public String getMode() {
    return mode;
  }

  public void setMode(String mode) {
    this.mode = mode;
  }

  public String getOwnerPrincipalId() {
    return ownerPrincipalId;
  }

  public void setOwnerPrincipalId(String ownerPrincipalId) {
    this.ownerPrincipalId = ownerPrincipalId;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getTerminalReason() {
    return terminalReason;
  }

  public void setTerminalReason(String terminalReason) {
    this.terminalReason = terminalReason;
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  public void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }

  public boolean isPartialOutputIncomplete() {
    return partialOutputIncomplete;
  }

  public void setPartialOutputIncomplete(boolean partialOutputIncomplete) {
    this.partialOutputIncomplete = partialOutputIncomplete;
  }

  public long getLastSeq() {
    return lastSeq;
  }

  public void setLastSeq(long lastSeq) {
    this.lastSeq = lastSeq;
  }

  public Instant getAcceptedAt() {
    return acceptedAt;
  }

  public void setAcceptedAt(Instant acceptedAt) {
    this.acceptedAt = acceptedAt;
  }

  public Instant getStartedAt() {
    return startedAt;
  }

  public void setStartedAt(Instant startedAt) {
    this.startedAt = startedAt;
  }

  public Instant getDeadlineAt() {
    return deadlineAt;
  }

  public void setDeadlineAt(Instant deadlineAt) {
    this.deadlineAt = deadlineAt;
  }

  public Instant getFinishedAt() {
    return finishedAt;
  }

  public void setFinishedAt(Instant finishedAt) {
    this.finishedAt = finishedAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }

  public String getWaitingRequestId() {
    return waitingRequestId;
  }

  public void setWaitingRequestId(String waitingRequestId) {
    this.waitingRequestId = waitingRequestId;
  }

  public String getSuspendedStateJson() {
    return suspendedStateJson;
  }

  public void setSuspendedStateJson(String suspendedStateJson) {
    this.suspendedStateJson = suspendedStateJson;
  }

  public String getProjectId() {
    return projectId;
  }

  public void setProjectId(String projectId) {
    this.projectId = projectId;
  }

  public String getEnv() {
    return env;
  }

  public void setEnv(String env) {
    this.env = env;
  }

  public String getIdempotencyKey() {
    return idempotencyKey;
  }

  public void setIdempotencyKey(String idempotencyKey) {
    this.idempotencyKey = idempotencyKey;
  }

  public String getRequestHash() {
    return requestHash;
  }

  public void setRequestHash(String requestHash) {
    this.requestHash = requestHash;
  }

  public String getCallbackUrl() {
    return callbackUrl;
  }

  public void setCallbackUrl(String callbackUrl) {
    this.callbackUrl = callbackUrl;
  }

  public String getCallbackHeadersJson() {
    return callbackHeadersJson;
  }

  public void setCallbackHeadersJson(String callbackHeadersJson) {
    this.callbackHeadersJson = callbackHeadersJson;
  }

  public String getExternalRef() {
    return externalRef;
  }

  public void setExternalRef(String externalRef) {
    this.externalRef = externalRef;
  }

  public Instant getHeartbeatAt() {
    return heartbeatAt;
  }

  public void setHeartbeatAt(Instant heartbeatAt) {
    this.heartbeatAt = heartbeatAt;
  }

  public int getTimeoutSeconds() {
    return timeoutSeconds;
  }

  public void setTimeoutSeconds(int timeoutSeconds) {
    this.timeoutSeconds = timeoutSeconds;
  }

  public int getMaxIterations() {
    return maxIterations;
  }

  public void setMaxIterations(int maxIterations) {
    this.maxIterations = maxIterations;
  }
}

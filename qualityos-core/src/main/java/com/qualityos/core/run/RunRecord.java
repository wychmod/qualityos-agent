package com.qualityos.core.run;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import java.time.Instant;

/** 运行的持久化视图。 */
public record RunRecord(
    String runId,
    String sessionId,
    String parentRunId,
    String profileName,
    String entryPoint,
    RunMode mode,
    String ownerPrincipalId,
    String traceId,
    RunStatus status,
    String terminalReason,
    String errorMessage,
    boolean partialOutputIncomplete,
    long lastSeq,
    Instant acceptedAt,
    Instant startedAt,
    Instant deadlineAt,
    Instant finishedAt,
    Instant updatedAt,
    String waitingRequestId,
    String suspendedStateJson,
    String projectId,
    String env) {

  public RunRecord {
    projectId =
        (projectId == null || projectId.isBlank()) ? ProjectContext.DEFAULT_PROJECT_ID : projectId;
    env = (env == null || env.isBlank()) ? ProjectContext.DEFAULT_ENV : env;
  }

  /** 022 既有 20 参构造兼容：自动继承当前线程的 {@link ProjectContextHolder} 作用域。 */
  public RunRecord(
      String runId,
      String sessionId,
      String parentRunId,
      String profileName,
      String entryPoint,
      RunMode mode,
      String ownerPrincipalId,
      String traceId,
      RunStatus status,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      Instant acceptedAt,
      Instant startedAt,
      Instant deadlineAt,
      Instant finishedAt,
      Instant updatedAt,
      String waitingRequestId,
      String suspendedStateJson) {
    this(
        runId,
        sessionId,
        parentRunId,
        profileName,
        entryPoint,
        mode,
        ownerPrincipalId,
        traceId,
        status,
        terminalReason,
        errorMessage,
        partialOutputIncomplete,
        lastSeq,
        acceptedAt,
        startedAt,
        deadlineAt,
        finishedAt,
        updatedAt,
        waitingRequestId,
        suspendedStateJson,
        ProjectContextHolder.current().projectId(),
        ProjectContextHolder.current().env());
  }

  /** 018 既有构造兼容：未进入交互等待时两个新列为 null。 */
  public RunRecord(
      String runId,
      String sessionId,
      String parentRunId,
      String profileName,
      String entryPoint,
      RunMode mode,
      String ownerPrincipalId,
      String traceId,
      RunStatus status,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      Instant acceptedAt,
      Instant startedAt,
      Instant deadlineAt,
      Instant finishedAt,
      Instant updatedAt) {
    this(
        runId,
        sessionId,
        parentRunId,
        profileName,
        entryPoint,
        mode,
        ownerPrincipalId,
        traceId,
        status,
        terminalReason,
        errorMessage,
        partialOutputIncomplete,
        lastSeq,
        acceptedAt,
        startedAt,
        deadlineAt,
        finishedAt,
        updatedAt,
        null,
        null);
  }
}

package com.qualityos.core.run;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import java.time.Instant;

/**
 * 运行的持久化视图。
 *
 * <p>PRD-Q05 在其上追加异步受理所需的八个列（幂等键、请求摘要、回调地址、外部引用、心跳、超时与轮数预算）；它们对同步运行保持 {@code null} /
 * 默认值，因此既有构造路径逐项不变。
 */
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
    String env,
    String idempotencyKey,
    String requestHash,
    String callbackUrl,
    String externalRef,
    Instant heartbeatAt,
    Integer timeoutSeconds,
    Integer maxIterations,
    java.util.Map<String, String> callbackHeaders) {

  /** 同步运行的默认超时（秒）：与 {@link RunCoordinator#DEFAULT_TIMEOUT} 同口径。 */
  public static final int DEFAULT_TIMEOUT_SECONDS = 60;

  /** 同步运行的默认轮数上限：与 {@code Profile.Settings.DEFAULT_MAX_ITERATIONS} 同口径。 */
  public static final int DEFAULT_MAX_ITERATIONS = 10;

  public RunRecord {
    projectId =
        (projectId == null || projectId.isBlank()) ? ProjectContext.DEFAULT_PROJECT_ID : projectId;
    env = (env == null || env.isBlank()) ? ProjectContext.DEFAULT_ENV : env;
    // 预算列在库里是 NOT NULL：缺省一律落成同步口径的值，而不是让 null 漏到持久层。
    // 用 Integer.valueOf 而不是三元里的 int 字面量：后者会「拆箱再装箱」（BX_UNBOXING_IMMEDIATELY_REBOXED）。
    if (timeoutSeconds == null || timeoutSeconds.intValue() < 1) {
      timeoutSeconds = Integer.valueOf(DEFAULT_TIMEOUT_SECONDS);
    }
    if (maxIterations == null || maxIterations.intValue() < 1) {
      maxIterations = Integer.valueOf(DEFAULT_MAX_ITERATIONS);
    }
    // 回调头是受理期已校验的快照：不可变副本，之后任何对原 Map 的改动都不影响已受理的运行。
    callbackHeaders =
        (callbackHeaders == null || callbackHeaders.isEmpty())
            ? java.util.Map.of()
            : java.util.Map.copyOf(callbackHeaders);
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
        ProjectContextHolder.current().env(),
        null,
        null,
        null,
        null,
        null,
        Integer.valueOf(DEFAULT_TIMEOUT_SECONDS),
        Integer.valueOf(DEFAULT_MAX_ITERATIONS),
        java.util.Map.of());
  }

  /** 067 既有 22 参构造兼容：不含 PRD-Q05 的异步列。 */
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
      String suspendedStateJson,
      String projectId,
      String env) {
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
        projectId,
        env,
        null,
        null,
        null,
        null,
        null,
        Integer.valueOf(DEFAULT_TIMEOUT_SECONDS),
        Integer.valueOf(DEFAULT_MAX_ITERATIONS),
        java.util.Map.of());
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
        null,
        ProjectContextHolder.current().projectId(),
        ProjectContextHolder.current().env(),
        null,
        null,
        null,
        null,
        null,
        Integer.valueOf(DEFAULT_TIMEOUT_SECONDS),
        Integer.valueOf(DEFAULT_MAX_ITERATIONS),
        java.util.Map.of());
  }

  /** 是否为带回调的异步运行。 */
  public boolean hasCallback() {
    return callbackUrl != null && !callbackUrl.isBlank();
  }

  /** 返回仅替换心跳时刻的副本（其余列逐项相同）。 */
  public RunRecord withHeartbeatAt(Instant next) {
    return new RunRecord(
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
        projectId,
        env,
        idempotencyKey,
        requestHash,
        callbackUrl,
        externalRef,
        next,
        timeoutSeconds,
        maxIterations,
        callbackHeaders);
  }
}

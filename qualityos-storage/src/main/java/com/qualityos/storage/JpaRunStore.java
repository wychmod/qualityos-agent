package com.qualityos.storage;

import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** {@link RunStore} 的 JPA 实现。 */
public class JpaRunStore implements RunStore {

  private static final String RESTART_REASON = "RESTART_INTERRUPTED";

  /**
   * 057：只留下 {@code RUNNING} 快照的中断运行在 {@code error_message} 里的标记。
   *
   * <p>对外语义是「这次运行确实被中断了，但没有收尾结论，可以核对后恢复」。运维与前端按这一串判定可恢复性，因此必须是稳定字面量。
   */
  static final String RECOVERABLE_UNKNOWN = "RECOVERABLE=UNKNOWN";

  /** 回调头的 JSON 编解码器（与 webhook 投递表同一口径）。 */
  private static final com.fasterxml.jackson.databind.ObjectMapper HEADERS_MAPPER =
      new com.fasterxml.jackson.databind.ObjectMapper();

  private static final com.fasterxml.jackson.core.type.TypeReference<
          java.util.LinkedHashMap<String, String>>
      HEADERS_TYPE = new com.fasterxml.jackson.core.type.TypeReference<>() {};

  private final RunRepository repository;

  /** 057：快照存储（可选）。未装配时对账行为与 056 及以前逐项一致。 */
  private final com.qualityos.core.checkpoint.RunCheckpointStore checkpointStore;

  public JpaRunStore(RunRepository repository) {
    this(repository, null);
  }

  /**
   * 057 装配：对账时按最新快照区分「已有终态结论」与「只有过程快照、可核对后恢复」。
   *
   * @param repository 运行行仓储
   * @param checkpointStore 快照存储；null 时保持既有语义（全部收成普通失败）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：两个参数都是 Spring 注入的共享协作者，本类只调用其方法，不返回它们，也不暴露其内部集合。" + "撤销条件：新增暴露上述字段的 getter。")
  public JpaRunStore(
      RunRepository repository, com.qualityos.core.checkpoint.RunCheckpointStore checkpointStore) {
    this.repository = repository;
    this.checkpointStore = checkpointStore;
  }

  @Override
  public void insert(RunRecord record) {
    RunEntity entity = new RunEntity();
    entity.setRunId(record.runId());
    entity.setSessionId(record.sessionId());
    entity.setParentRunId(record.parentRunId());
    entity.setProfileName(record.profileName());
    entity.setEntryPoint(record.entryPoint());
    entity.setMode(record.mode() == null ? RunMode.NORMAL.name() : record.mode().name());
    entity.setOwnerPrincipalId(record.ownerPrincipalId());
    entity.setTraceId(record.traceId());
    entity.setStatus(record.status().name());
    entity.setTerminalReason(record.terminalReason());
    entity.setErrorMessage(record.errorMessage());
    entity.setPartialOutputIncomplete(record.partialOutputIncomplete());
    entity.setLastSeq(record.lastSeq());
    entity.setAcceptedAt(record.acceptedAt());
    entity.setStartedAt(record.startedAt());
    entity.setDeadlineAt(record.deadlineAt());
    entity.setFinishedAt(record.finishedAt());
    entity.setUpdatedAt(record.updatedAt());
    entity.setWaitingRequestId(record.waitingRequestId());
    entity.setSuspendedStateJson(record.suspendedStateJson());
    entity.setProjectId(record.projectId());
    entity.setEnv(record.env());
    entity.setIdempotencyKey(record.idempotencyKey());
    entity.setRequestHash(record.requestHash());
    entity.setCallbackUrl(record.callbackUrl());
    entity.setCallbackHeadersJson(writeHeaders(record.callbackHeaders()));
    entity.setExternalRef(record.externalRef());
    entity.setHeartbeatAt(record.heartbeatAt());
    entity.setTimeoutSeconds(
        record.timeoutSeconds() == null
            ? RunRecord.DEFAULT_TIMEOUT_SECONDS
            : record.timeoutSeconds().intValue());
    entity.setMaxIterations(
        record.maxIterations() == null
            ? RunRecord.DEFAULT_MAX_ITERATIONS
            : record.maxIterations().intValue());
    entity.insertAsNew();
    repository.save(entity);
  }

  @Override
  public Optional<RunRecord> findById(String runId) {
    return repository.findById(runId).map(JpaRunStore::toRecord);
  }

  @Override
  public boolean markRunning(String runId, Instant startedAt) {
    return repository.markRunning(runId, startedAt) == 1;
  }

  @Override
  public boolean transitionToTerminal(
      String runId,
      RunStatus terminalStatus,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      Instant finishedAt) {
    return repository.transitionToTerminal(
            runId,
            terminalStatus.name(),
            terminalReason,
            errorMessage,
            partialOutputIncomplete,
            lastSeq,
            finishedAt)
        == 1;
  }

  @Override
  public void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete) {
    repository.noteProgress(runId, lastSeq, Instant.now(), partialOutputIncomplete);
  }

  @Override
  public boolean delete(String runId) {
    if (runId == null || runId.isBlank() || !repository.existsById(runId)) {
      return false;
    }
    repository.deleteById(runId);
    return true;
  }

  @Override
  public int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage) {
    String reason = terminalReason == null ? RESTART_REASON : terminalReason;
    List<RunEntity> rows = repository.findByStatusIn(List.of("ACCEPTED", "RUNNING"));
    for (RunEntity row : rows) {
      row.setPartialOutputIncomplete(row.getLastSeq() > 1);
      row.setStatus(RunStatus.FAILED.name());
      row.setTerminalReason(reason);
      // 057 FR-017：只有过程快照的中断运行保留恢复线索；已有 COMPLETE 终态快照或无快照的保持既有语义。
      // 快照本身一律不删除——删除会让「哪些调用可能已经生效」永远无从核对。
      row.setErrorMessage(recoverableReason(row.getRunId(), errorMessage));
      row.setFinishedAt(now);
      row.setUpdatedAt(now);
    }
    if (!rows.isEmpty()) {
      repository.saveAll(rows);
    }
    return rows.size();
  }

  /**
   * PRD-Q05：启动对账并返回被收敛的行（供回调补偿）。
   *
   * <p>与 {@link #reconcileOrphanedRuns} 的判定差异只有一条：{@code RUNNING} 行若<b>心跳仍在阈值内</b>，说明另一实例
   * 可能正持有它（多实例部署的滚动重启），不能当成孤儿。心跳为 {@code NULL} 或早于阈值才是真孤儿。
   *
   * <p>{@code ACCEPTED} 行不参与心跳判定：受理后从未开始运行的行没有心跳是正常的，沿用 018 一条不落收敛的口径， 否则「受理后立刻重启」会留下一条永远 {@code
   * ACCEPTED} 的行，把会话锁钉死。
   *
   * @param now 当前时刻
   * @param terminalReason 终态原因码
   * @param errorMessage 写入 {@code error_message} 的说明
   * @param orphanCutoff 心跳阈值时刻（{@code heartbeat_at < cutoff} 视为孤儿）
   * @return 本次被收敛的行
   */
  @Override
  public List<RunRecord> reconcileOrphanedRunsReturningRecords(
      Instant now, String terminalReason, String errorMessage, Instant orphanCutoff) {
    String reason = terminalReason == null ? RESTART_REASON : terminalReason;
    List<RunEntity> orphaned =
        repository.findByStatusIn(List.of("ACCEPTED", "RUNNING")).stream()
            .filter(row -> "ACCEPTED".equals(row.getStatus()) || staleHeartbeat(row, orphanCutoff))
            .toList();
    for (RunEntity row : orphaned) {
      row.setPartialOutputIncomplete(row.getLastSeq() > 1);
      row.setStatus(RunStatus.FAILED.name());
      row.setTerminalReason(reason);
      row.setErrorMessage(recoverableReason(row.getRunId(), errorMessage));
      row.setFinishedAt(now);
      row.setUpdatedAt(now);
    }
    if (!orphaned.isEmpty()) {
      repository.saveAll(orphaned);
    }
    return orphaned.stream().map(JpaRunStore::toRecord).toList();
  }

  /** 心跳是否已经过期（{@code null} 视为过期：从未上报过心跳的 RUNNING 行没有存活证据）。 */
  static boolean staleHeartbeat(RunEntity row, Instant cutoff) {
    if (cutoff == null) {
      return true;
    }
    Instant heartbeat = row.getHeartbeatAt();
    return heartbeat == null || heartbeat.isBefore(cutoff);
  }

  /**
   * 对账时写入的 {@code error_message}：可恢复的运行额外标 {@link #RECOVERABLE_UNKNOWN}。
   *
   * @param runId 运行标识
   * @param fallback 原有错误说明
   * @return 写入的错误说明
   */
  private String recoverableReason(String runId, String fallback) {
    if (checkpointStore == null) {
      return fallback;
    }
    try {
      return checkpointStore
          .findLatestByRunId(runId)
          .filter(
              latest -> latest.status() == com.qualityos.core.checkpoint.CheckpointStatus.RUNNING)
          .map(latest -> RECOVERABLE_UNKNOWN)
          .orElse(fallback);
    } catch (RuntimeException unreadable) {
      // 读不到快照时按既有语义处理：宁可少标一次可恢复，也不把未知状态写成可恢复。
      return fallback;
    }
  }

  @Override
  public boolean markWaiting(
      String runId,
      String waitingRequestId,
      String suspendedStateJson,
      long lastSeq,
      Instant updatedAt) {
    return repository.markWaiting(runId, waitingRequestId, suspendedStateJson, lastSeq, updatedAt)
        == 1;
  }

  @Override
  public boolean resumeFromWaiting(
      String runId,
      String expectedWaitingRequestId,
      Instant newSegmentDeadlineAt,
      Instant updatedAt) {
    return repository.resumeFromWaiting(
            runId, expectedWaitingRequestId, newSegmentDeadlineAt, updatedAt)
        == 1;
  }

  @Override
  public Optional<RunRecord> findWaitingBySessionId(String sessionId) {
    return repository.findBySessionIdAndStatus(sessionId, RunStatus.WAITING_INPUT.name()).stream()
        .findFirst()
        .map(JpaRunStore::toRecord);
  }

  @Override
  public List<RunRecord> findAllWaiting() {
    return repository.findByStatus(RunStatus.WAITING_INPUT.name()).stream()
        .map(JpaRunStore::toRecord)
        .toList();
  }

  static RunRecord toRecord(RunEntity entity) {
    return new RunRecord(
        entity.getRunId(),
        entity.getSessionId(),
        entity.getParentRunId(),
        entity.getProfileName(),
        entity.getEntryPoint(),
        mode(entity.getMode()),
        entity.getOwnerPrincipalId(),
        entity.getTraceId(),
        status(entity.getStatus()),
        entity.getTerminalReason(),
        entity.getErrorMessage(),
        entity.isPartialOutputIncomplete(),
        entity.getLastSeq(),
        entity.getAcceptedAt(),
        entity.getStartedAt(),
        entity.getDeadlineAt(),
        entity.getFinishedAt(),
        entity.getUpdatedAt(),
        entity.getWaitingRequestId(),
        entity.getSuspendedStateJson(),
        entity.getProjectId(),
        entity.getEnv(),
        entity.getIdempotencyKey(),
        entity.getRequestHash(),
        entity.getCallbackUrl(),
        entity.getExternalRef(),
        entity.getHeartbeatAt(),
        Integer.valueOf(entity.getTimeoutSeconds()),
        Integer.valueOf(entity.getMaxIterations()),
        readHeaders(entity.getCallbackHeadersJson()));
  }

  /** 回调头 → JSON 原文；空表写 {@code null}（库里「没有自定义头」就是一个 NULL）。 */
  private static String writeHeaders(java.util.Map<String, String> headers) {
    if (headers == null || headers.isEmpty()) {
      return null;
    }
    try {
      return HEADERS_MAPPER.writeValueAsString(new java.util.LinkedHashMap<>(headers));
    } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
      throw new IllegalStateException("回调头序列化失败", failure);
    }
  }

  /** JSON 原文 → 头表；解析失败按「没有自定义头」处理（头是可选装饰，绝不能让运行行读不出来）。 */
  private static java.util.Map<String, String> readHeaders(String json) {
    if (json == null || json.isBlank()) {
      return java.util.Map.of();
    }
    try {
      return HEADERS_MAPPER.readValue(json, HEADERS_TYPE);
    } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
      return java.util.Map.of();
    }
  }

  @Override
  public boolean touchHeartbeat(String runId, Instant heartbeatAt) {
    if (runId == null || runId.isBlank() || heartbeatAt == null) {
      return false;
    }
    return repository.touchHeartbeat(runId, heartbeatAt) == 1;
  }

  @Override
  public Optional<RunRecord> findByIdempotencyKey(String projectId, String env, String key) {
    if (key == null || key.isBlank()) {
      return Optional.empty();
    }
    return repository
        .findByProjectIdAndEnvAndIdempotencyKey(projectId, env, key)
        .map(JpaRunStore::toRecord);
  }

  @Override
  public List<RunRecord> findTerminalRunsPendingCallback(int limit) {
    int effective = limit <= 0 ? 100 : limit;
    return repository
        .findTerminalWithCallback(org.springframework.data.domain.PageRequest.of(0, effective))
        .stream()
        .map(JpaRunStore::toRecord)
        .toList();
  }

  private static RunMode mode(String value) {
    if (value == null || value.isBlank()) {
      return RunMode.NORMAL;
    }
    return RunMode.valueOf(value);
  }

  private static RunStatus status(String value) {
    return RunStatus.valueOf(value);
  }
}

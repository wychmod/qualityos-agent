package com.qualityos.core.run;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 运行持久化契约。终态更新必须是条件写入。 */
public interface RunStore {

  void insert(RunRecord record);

  Optional<RunRecord> findById(String runId);

  /** 仅当当前仍是 ACCEPTED 时改成 RUNNING。 */
  boolean markRunning(String runId, Instant startedAt);

  /** 单终态条件更新。仅当状态仍是 ACCEPTED、RUNNING 或 WAITING_INPUT 时返回 true。 */
  boolean transitionToTerminal(
      String runId,
      RunStatus terminalStatus,
      String terminalReason,
      String errorMessage,
      boolean partialOutputIncomplete,
      long lastSeq,
      Instant finishedAt);

  /** 记录序号水位。已经终态的行不受影响。 */
  void noteProgress(String runId, long lastSeq, boolean partialOutputIncomplete);

  /**
   * 删除一条运行记录（仅用于异步执行器拒绝受理时的回滚：返回 429 前不该留下运行行）。
   *
   * <p>默认返回 {@code false}：未实现删除能力的轻量替身保持既有语义。
   */
  default boolean delete(String runId) {
    return false;
  }

  /** 把上次进程留下的 ACCEPTED / RUNNING 收敛成失败。不含 WAITING_INPUT。 */
  int reconcileOrphanedRuns(Instant now, String terminalReason, String errorMessage);

  /** 022：条件更新 RUNNING -> WAITING_INPUT，并保存等待请求与挂起快照。 */
  default boolean markWaiting(
      String runId,
      String waitingRequestId,
      String suspendedStateJson,
      long lastSeq,
      Instant updatedAt) {
    return false;
  }

  /** 022：条件更新 WAITING_INPUT -> RUNNING，清等待列并刷新本段活动截止时间。 */
  default boolean resumeFromWaiting(
      String runId,
      String expectedWaitingRequestId,
      Instant newSegmentDeadlineAt,
      Instant updatedAt) {
    return false;
  }

  /** 022：查指定会话当前是否处于 WAITING_INPUT。 */
  default Optional<RunRecord> findWaitingBySessionId(String sessionId) {
    return Optional.empty();
  }

  /** 022：启动期查所有 WAITING_INPUT 运行。 */
  default List<RunRecord> findAllWaiting() {
    return List.of();
  }

  /**
   * PRD-Q05：启动对账用——把上次进程留下的 {@code ACCEPTED} / 心跳过期的 {@code RUNNING} 收敛成失败，并返回被收敛的行。
   *
   * <p>与 {@link #reconcileOrphanedRuns} 的差别有两条：① 返回被收敛的行——回调补偿需要「这一批里有哪几条带 {@code
   * callback_url}」，才能为它们补建待投递记录；② {@code RUNNING} 行要按心跳阈值判定，心跳还新鲜的可能是另一实例 正在跑的（多实例滚动重启），不能误杀。
   *
   * <p>默认实现委托给既有方法并返回空表——尚未实现该能力的测试替身因此保持可编译，行为与改动前一致。
   *
   * @param now 当前时刻
   * @param terminalReason 终态原因码（{@code RESTART_INTERRUPTED}）
   * @param errorMessage 写入 {@code error_message} 的说明
   * @param orphanCutoff 心跳阈值时刻：{@code heartbeat_at IS NULL OR heartbeat_at < cutoff} 视为孤儿
   * @return 被本次收敛的行（不含已经终态的行）
   */
  default List<RunRecord> reconcileOrphanedRunsReturningRecords(
      Instant now, String terminalReason, String errorMessage, Instant orphanCutoff) {
    reconcileOrphanedRuns(now, terminalReason, errorMessage);
    return List.of();
  }

  /**
   * PRD-Q05：刷新运行心跳（{@code runs.heartbeat_at}）。
   *
   * <p>只对 {@code ACCEPTED} / {@code RUNNING} 且成功转换的行生效；运行已终态时什么都不写，避免把终态行的时间线改脏。
   *
   * @param runId 运行标识
   * @param heartbeatAt 心跳时刻
   * @return 是否真的写入（行不存在或已终态为 {@code false}）
   */
  default boolean touchHeartbeat(String runId, Instant heartbeatAt) {
    return false;
  }

  /**
   * PRD-Q05：按 {@code (projectId, env, idempotencyKey)} 查已有运行。
   *
   * <p>幂等判定必须在任何并发闸门之前完成，否则重试会被自己限流成 429。
   *
   * @return 命中的运行；未命中为空
   */
  default Optional<RunRecord> findByIdempotencyKey(String projectId, String env, String key) {
    return Optional.empty();
  }

  /**
   * PRD-Q05：终态运行里带 {@code callback_url} 但还没有回调记录的那些，供启动补偿。
   *
   * <p>默认返回空表：未实现该能力的存储（轻量单测替身）保持既有语义，不假装有补偿工作要做。
   */
  default List<RunRecord> findTerminalRunsPendingCallback(int limit) {
    return List.of();
  }
}

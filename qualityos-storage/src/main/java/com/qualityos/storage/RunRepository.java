package com.qualityos.storage;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** runs 表仓储。终态更新带状态条件，避免后写覆盖先确定的终态。 */
public interface RunRepository extends JpaRepository<RunEntity, String> {

  List<RunEntity> findByStatusIn(List<String> statuses);

  List<RunEntity> findByStatus(String status);

  List<RunEntity> findBySessionIdAndStatus(String sessionId, String status);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.status = 'WAITING_INPUT',
          r.waitingRequestId = :requestId,
          r.suspendedStateJson = :suspendedStateJson,
          r.lastSeq = :seq,
          r.updatedAt = :now
      where r.runId = :runId and r.status = 'RUNNING'
      """)
  int markWaiting(String runId, String requestId, String suspendedStateJson, long seq, Instant now);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.status = 'RUNNING',
          r.waitingRequestId = null,
          r.suspendedStateJson = null,
          r.deadlineAt = :deadlineAt,
          r.updatedAt = :now
      where r.runId = :runId
        and r.status = 'WAITING_INPUT'
        and r.waitingRequestId = :requestId
      """)
  int resumeFromWaiting(String runId, String requestId, Instant deadlineAt, Instant now);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.status = 'RUNNING', r.startedAt = :startedAt, r.updatedAt = :startedAt
      where r.runId = :runId and r.status = 'ACCEPTED'
      """)
  int markRunning(String runId, Instant startedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.status = :status,
          r.terminalReason = :reason,
          r.errorMessage = :error,
          r.partialOutputIncomplete = :partial,
          r.lastSeq = :seq,
          r.finishedAt = :finishedAt,
          r.updatedAt = :finishedAt
      where r.runId = :runId
        and (r.status = 'ACCEPTED' or r.status = 'RUNNING' or r.status = 'WAITING_INPUT')
      """)
  int transitionToTerminal(
      String runId,
      String status,
      String reason,
      String error,
      boolean partial,
      long seq,
      Instant finishedAt);

  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.lastSeq = :seq, r.updatedAt = :now, r.partialOutputIncomplete = :partial
      where r.runId = :runId
        and (r.status = 'ACCEPTED' or r.status = 'RUNNING' or r.status = 'WAITING_INPUT')
      """)
  int noteProgress(String runId, long seq, Instant now, boolean partial);

  /** PRD-Q05：幂等查询——同一 (projectId, env, key) 至多一条（部分唯一索引保证）。 */
  Optional<RunEntity> findByProjectIdAndEnvAndIdempotencyKey(
      String projectId, String env, String idempotencyKey);

  /**
   * PRD-Q05：心跳刷新。
   *
   * <p>条件里带「仍可推进」：已终态的行不该被心跳改写，否则终态行的 {@code updated_at} 会随巡检跳变， 让「什么时候真正结束」变得不可读。
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update RunEntity r
      set r.heartbeatAt = :heartbeatAt, r.updatedAt = :heartbeatAt
      where r.runId = :runId
        and (r.status = 'ACCEPTED' or r.status = 'RUNNING')
      """)
  int touchHeartbeat(String runId, Instant heartbeatAt);

  /**
   * PRD-Q05：启动对账的候选——心跳为空或早于阈值的 RUNNING 行。
   *
   * <p>{@code ACCEPTED} 不在此列：受理后从未开始的行没有心跳是正常的，由既有 {@code reconcileOrphanedRuns} 按 018 的语义统一收敛。
   */
  @Query(
      """
      select r from RunEntity r
      where r.status = 'RUNNING'
        and (r.heartbeatAt is null or r.heartbeatAt < :cutoff)
      """)
  List<RunEntity> findRunningWithStaleHeartbeat(Instant cutoff);

  /**
   * PRD-Q05：终态且带回调地址、<b>但还没有投递记录</b>的运行（启动补偿扫描）。
   *
   * <p><b>必须排除已有投递记录的行</b>：补偿按批（默认 100）取候选后逐条补建。若候选集只按 {@code finishedAt asc} 取前 N
   * 条、不排除「已经回调过」的历史行，那么当库里带回调的终态行超过一个批大小（长时间运行后必然如此）时，整批窗口会被这些
   * 早已投递成功的历史行占满，<b>较新的</b>「终态已落库、回调还没写进去就崩了」的那一条永远排不进来——补偿形同没有，CI 只能等到 超时。这里用 {@code not exists}
   * 子查询把「已有记录」在 SQL 侧排掉，候选集因此恒等于「真正待补偿」的集合。
   */
  @Query(
      """
      select r from RunEntity r
      where r.callbackUrl is not null
        and r.status in ('COMPLETED', 'FAILED', 'TIMED_OUT', 'CANCELLED')
        and not exists (
          select d.deliveryId from WebhookDeliveryEntity d where d.runId = r.runId)
      order by r.finishedAt asc
      """)
  List<RunEntity> findTerminalWithCallback(PageRequest pageRequest);
}

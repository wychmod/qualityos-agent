package com.qualityos.storage.webhook;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code run_webhook_deliveries} 仓储（PRD-Q05）。
 *
 * <p>认领与结算是整个 Outbox 的并发核心，两者都写成<b>带状态前置条件的 UPDATE</b>：
 *
 * <ul>
 *   <li>认领先用 {@code select ... where status in (...) and next_retry_at <= now} 拿候选，再逐条 {@code
 *       update ... set status='DISPATCHING' where delivery_id = ? and status in
 *       ('PENDING','RETRYING')}。 影响行数为 0 说明别人抢先认领了，跳过即可——查询与更新分开是必要的，因为部分数据库不支持 「UPDATE ...
 *       LIMIT」的返回行形态；
 *   <li>结算带上 {@code status='DISPATCHING' and attempt_count=:expected}，避免租约过期后另一线程已重投成功时把结论改回失败。
 * </ul>
 */
public interface WebhookDeliveryRepository extends JpaRepository<WebhookDeliveryEntity, String> {

  Optional<WebhookDeliveryEntity> findByRunId(String runId);

  List<WebhookDeliveryEntity> findByStatusAndProjectIdAndEnvOrderByCreatedAtDesc(
      String status, String projectId, String env, PageRequest pageRequest);

  List<WebhookDeliveryEntity> findByProjectIdAndEnvOrderByCreatedAtDesc(
      String projectId, String env, PageRequest pageRequest);

  List<WebhookDeliveryEntity> findByRunIdAndProjectIdAndEnvOrderByCreatedAtDesc(
      String runId, String projectId, String env, PageRequest pageRequest);

  List<WebhookDeliveryEntity> findByStatusAndRunIdAndProjectIdAndEnvOrderByCreatedAtDesc(
      String status, String runId, String projectId, String env, PageRequest pageRequest);

  /**
   * 到期候选：可认领且已到重试时刻。
   *
   * <p><b>必须包含租约过期的 {@code DISPATCHING}</b>：进程崩在「已认领、还没结算」之间时，那一行会永远停在 {@code
   * DISPATCHING}；租约到期后允许再次认领，才是真的「可恢复」而不是「永久卡住」。租约到期时刻就存在 {@code next_retry_at} 里。
   */
  @Query(
      """
      select d from WebhookDeliveryEntity d
      where d.status in ('PENDING', 'RETRYING', 'DISPATCHING')
        and (d.nextRetryAt is null or d.nextRetryAt <= :now)
      order by d.createdAt asc
      """)
  List<WebhookDeliveryEntity> findDue(Instant now, PageRequest pageRequest);

  /**
   * 认领：只有仍处于可认领态（或租约已过期的 {@code DISPATCHING}）才改成 {@code DISPATCHING}。
   *
   * @return 影响行数（0 = 被别人抢先或租约未过期）
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update WebhookDeliveryEntity d
      set d.status = 'DISPATCHING',
          d.nextRetryAt = :leaseUntil,
          d.updatedAt = :now
      where d.deliveryId = :deliveryId
        and (d.status in ('PENDING', 'RETRYING')
             or (d.status = 'DISPATCHING' and d.nextRetryAt <= :now))
      """)
  int claim(String deliveryId, Instant now, Instant leaseUntil);

  /**
   * 结算：只在「仍由本次尝试持有」时改写结论。
   *
   * @return 影响行数（0 = 认领已被别人接手）
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update WebhookDeliveryEntity d
      set d.status = :nextStatus,
          d.attemptCount = :attemptCount,
          d.nextRetryAt = :nextRetryAt,
          d.lastHttpStatus = :lastHttpStatus,
          d.lastError = :lastError,
          d.updatedAt = :now
      where d.deliveryId = :deliveryId
        and d.status = 'DISPATCHING'
        and d.attemptCount = :expectedAttemptCount
      """)
  int settle(
      String deliveryId,
      int expectedAttemptCount,
      String nextStatus,
      int attemptCount,
      Instant nextRetryAt,
      Integer lastHttpStatus,
      String lastError,
      Instant now);

  /** 人工重放：只有死信 / 沙箱拦截可以被重放。 */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Transactional(rollbackFor = Exception.class)
  @Query(
      """
      update WebhookDeliveryEntity d
      set d.status = 'PENDING',
          d.attemptCount = 0,
          d.nextRetryAt = :now,
          d.lastError = null,
          d.updatedAt = :now
      where d.deliveryId = :deliveryId
        and d.status in ('DEAD_LETTER', 'FAILED_SANDBOX')
      """)
  int replay(String deliveryId, Instant now);
}

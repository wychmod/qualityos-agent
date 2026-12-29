package com.qualityos.core.webhook;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 回调投递记录的持久化端口（Transactional Outbox，PRD-Q05 / FR-004）。
 *
 * <p>三个写方法都自带事务边界，且都<b>以条件更新实现</b>：
 *
 * <ul>
 *   <li>{@link #enqueue} 依赖 {@code run_id} 唯一索引——重复调用只会被数据库挡住，不会多出一条记录；
 *   <li>{@link #claimDue} 用 {@code status IN (PENDING, RETRYING) AND next_retry_at <= now} 做 CAS，
 *       把认领到的行改成 {@code DISPATCHING} 并写租约；并发巡检里只有一个线程能赢；
 *   <li>{@link #settle} 用 {@code status = DISPATCHING AND attempt_count = 预期值} 做 CAS，避免「认领超时后
 *       另一个线程已经重投成功」时把结论改写回失败。
 * </ul>
 *
 * <p>默认实现返回空 / {@code false}，让尚未接入该能力的测试替身保持可编译。
 */
public interface WebhookDeliveryStore {

  /**
   * 写入一条待投递记录（幂等）。
   *
   * @return {@code true} 表示本次真的新建；{@code false} 表示该运行已有记录（唯一索引挡住）
   */
  default boolean enqueue(WebhookDelivery delivery) {
    return false;
  }

  /** 按投递标识查询（不区分项目——调用方另行做 {@code matchesProjectScope}）。 */
  default Optional<WebhookDelivery> find(String deliveryId) {
    return Optional.empty();
  }

  /** 按运行查询：表上有 UNIQUE(run_id)，至多一条。 */
  default Optional<WebhookDelivery> findByRunId(String runId) {
    return Optional.empty();
  }

  /**
   * 按状态 / 运行列出投递记录（管理端查询）。
   *
   * @param status 状态过滤；{@code null} 不过滤
   * @param runId 运行过滤；{@code null} 不过滤
   * @param projectId 作用域项目（必填，管理端只能看自己作用域内的）
   * @param env 作用域环境（必填）
   * @param limit 条数上限
   */
  default List<WebhookDelivery> list(
      WebhookDeliveryStatus status, String runId, String projectId, String env, int limit) {
    return List.of();
  }

  /**
   * 原子认领一批到期记录：{@code PENDING|RETRYING} 且 {@code next_retry_at <= now} → {@code DISPATCHING}， 并把
   * {@code next_retry_at} 写成租约到期时刻。
   *
   * @param now 当前时刻
   * @param limit 单次最多认领条数
   * @param leaseDuration 租约时长（认领后多久未结算即可被再次认领）
   * @return 本次真正认领到的记录（已带新的状态与租约）
   */
  default List<WebhookDelivery> claimDue(Instant now, int limit, java.time.Duration leaseDuration) {
    return List.of();
  }

  /**
   * 按标识原子认领一条记录（人工重放后立即投递用的单条入口）。
   *
   * <p>与 {@link #claimDue} 同一套 CAS 语义：只有 {@code PENDING} / {@code RETRYING}（或租约已过期的 {@code
   * DISPATCHING}）才能被认领。
   *
   * @param deliveryId 投递标识
   * @param now 当前时刻
   * @param leaseDuration 租约时长
   * @return 是否认领成功（{@code false} = 他人持有或已终态）
   */
  default boolean claim(String deliveryId, Instant now, java.time.Duration leaseDuration) {
    return false;
  }

  /**
   * 结算一次投递尝试。
   *
   * @param deliveryId 投递标识
   * @param expectedAttemptCount 认领时的尝试次数（CAS 条件）
   * @param expectedStatus 认领时的状态（{@code DISPATCHING}）
   * @param nextStatus 结论状态
   * @param attemptCount 结算后的尝试次数
   * @param nextRetryAt 下次可投递时刻（{@code PENDING} 租约、{@code RETRYING} 退避时刻、终态为 {@code null}）
   * @param lastHttpStatus 最近一次 HTTP 状态码；网络失败传 {@code null}
   * @param lastError 失败摘要（已脱敏、已 CRLF 净化）；成功传 {@code null}
   * @param now 结算时刻
   * @return 是否真的写成（CAS 失败为 {@code false}）
   */
  default boolean settle(
      String deliveryId,
      int expectedAttemptCount,
      WebhookDeliveryStatus expectedStatus,
      WebhookDeliveryStatus nextStatus,
      int attemptCount,
      Instant nextRetryAt,
      Integer lastHttpStatus,
      String lastError,
      Instant now) {
    return false;
  }

  /**
   * 人工重放：{@code DEAD_LETTER | FAILED_SANDBOX → PENDING}，尝试次数归零、清掉上次错误。
   *
   * <p>只有{@link WebhookDeliveryStatus#replayable()} 的两个状态能被重放；其余一律不改并返回 {@code false}。
   *
   * @param deliveryId 投递标识
   * @param now 当前时刻
   * @return 是否真的改成 {@code PENDING}
   */
  default boolean replay(String deliveryId, Instant now) {
    return false;
  }
}

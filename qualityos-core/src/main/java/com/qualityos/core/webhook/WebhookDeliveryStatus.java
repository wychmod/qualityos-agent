package com.qualityos.core.webhook;

/**
 * Webhook 投递状态（数据模型 §2）。
 *
 * <p>状态机是单向的，只有一个例外：
 *
 * <pre>
 *   PENDING | RETRYING --CAS claim--> DISPATCHING
 *   DISPATCHING --2xx--> DELIVERED
 *   DISPATCHING --非 2xx / 网络失败, 还有次数--> RETRYING
 *   DISPATCHING --非 2xx / 网络失败, 次数用尽--> DEAD_LETTER
 *   DISPATCHING --沙箱拒绝 / 任意 3xx--> FAILED_SANDBOX
 *   DEAD_LETTER | FAILED_SANDBOX --人工 /replay--> PENDING（attempt_count 归零）
 * </pre>
 *
 * <p>{@link #DISPATCHING} 的存在是为了 CAS 认领：轮询线程必须先用带条件的一次 UPDATE 把行「抢」到自己名下， 否则两次巡检会同时对同一条记录发 HTTP。
 */
public enum WebhookDeliveryStatus {

  /** 待投递（含刚受理与人工重放后）。 */
  PENDING,

  /** 已被某个投递线程认领，正在发 HTTP。 */
  DISPATCHING,

  /** 上一次失败，等到 {@code next_retry_at} 再试。 */
  RETRYING,

  /** 已收到 2xx。 */
  DELIVERED,

  /** 重试次数用尽，需人工重放。 */
  DEAD_LETTER,

  /** 沙箱拒绝或对端返回 3xx（{@code Redirect.NEVER} 下绝不跟随）。 */
  FAILED_SANDBOX;

  /** 是否还能被轮询线程认领。 */
  public boolean claimable() {
    return this == PENDING || this == RETRYING;
  }

  /** 是否允许人工重放。 */
  public boolean replayable() {
    return this == DEAD_LETTER || this == FAILED_SANDBOX;
  }
}

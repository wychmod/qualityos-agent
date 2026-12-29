package com.qualityos.storage.webhook;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/**
 * {@code run_webhook_deliveries} 表的 JPA 映射（PRD-Q05，Flyway V27）。
 *
 * <p>表结构唯一权威是双轨迁移脚本，本类只做映射。主键由调用方生成，{@link #insertAsNew()} 显式声明新增语义：
 * 重复主键必须抛错，绝不退化成覆盖写（否则同一次运行的投递载荷会被悄悄改掉）。
 *
 * <p>{@code headers_json} 只存 {@code X-Callback-*} 白名单头；<b>签名密钥不入任何列</b>——它每次投递时现算，
 * 落库等于把一个长期凭证写进可备份的数据文件。
 */
@Entity
@Table(name = "run_webhook_deliveries")
public class WebhookDeliveryEntity implements Persistable<String> {

  @Transient private boolean insertPending;

  @Id
  @Column(name = "delivery_id", nullable = false, length = 64)
  private String deliveryId;

  @Column(name = "run_id", nullable = false, unique = true, length = 64)
  private String runId;

  @Column(name = "project_id", nullable = false, length = 64)
  private String projectId;

  @Column(name = "env", nullable = false, length = 64)
  private String env;

  @Column(name = "callback_url", nullable = false)
  private String callbackUrl;

  @Column(name = "headers_json")
  private String headersJson;

  @Column(name = "payload_json", nullable = false)
  private String payloadJson;

  @Column(name = "status", nullable = false, length = 32)
  private String status;

  @Column(name = "attempt_count", nullable = false)
  private int attemptCount;

  @Column(name = "max_attempts", nullable = false)
  private int maxAttempts;

  @Column(name = "next_retry_at")
  private Instant nextRetryAt;

  @Column(name = "last_http_status")
  private Integer lastHttpStatus;

  @Column(name = "last_error")
  private String lastError;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  /** JPA 要求的无参构造。 */
  protected WebhookDeliveryEntity() {}

  public void insertAsNew() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return deliveryId;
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

  public String getDeliveryId() {
    return deliveryId;
  }

  public void setDeliveryId(String deliveryId) {
    this.deliveryId = deliveryId;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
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

  public String getCallbackUrl() {
    return callbackUrl;
  }

  public void setCallbackUrl(String callbackUrl) {
    this.callbackUrl = callbackUrl;
  }

  public String getHeadersJson() {
    return headersJson;
  }

  public void setHeadersJson(String headersJson) {
    this.headersJson = headersJson;
  }

  public String getPayloadJson() {
    return payloadJson;
  }

  public void setPayloadJson(String payloadJson) {
    this.payloadJson = payloadJson;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public int getAttemptCount() {
    return attemptCount;
  }

  public void setAttemptCount(int attemptCount) {
    this.attemptCount = attemptCount;
  }

  public int getMaxAttempts() {
    return maxAttempts;
  }

  public void setMaxAttempts(int maxAttempts) {
    this.maxAttempts = maxAttempts;
  }

  public Instant getNextRetryAt() {
    return nextRetryAt;
  }

  public void setNextRetryAt(Instant nextRetryAt) {
    this.nextRetryAt = nextRetryAt;
  }

  public Integer getLastHttpStatus() {
    return lastHttpStatus;
  }

  public void setLastHttpStatus(Integer lastHttpStatus) {
    this.lastHttpStatus = lastHttpStatus;
  }

  public String getLastError() {
    return lastError;
  }

  public void setLastError(String lastError) {
    this.lastError = lastError;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}

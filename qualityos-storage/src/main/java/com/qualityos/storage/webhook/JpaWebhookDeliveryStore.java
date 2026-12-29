package com.qualityos.storage.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.core.webhook.WebhookDeliveryStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link WebhookDeliveryStore} 的 JPA 实现（PRD-Q05）。
 *
 * <p><b>认领必须逐条条件更新</b>：先查出候选再逐条 {@code claim}，靠影响行数判断归属。批量改的话，两次并发巡检会拿到同一批候选， 然后一起发 HTTP——那正是
 * Outbox 最怕的重复投递。逐条 Claim 的代价是 N 次 UPDATE，但 N 是批大小（默认 16），可以接受。
 *
 * <p><b>入队靠唯一索引幂等</b>：{@code run_id} 上有 UNIQUE，重复入队只会撞约束；这里把约束冲突翻译成 {@code false}
 * （已有记录），而不是当成错误往上抛——启动补偿会反复尝试同一批终态运行。
 */
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：repository 是 Spring 注入的共享协作者，构造注入共享同一引用正是意图；本类不返回它，也不暴露其内部集合。"
            + "撤销条件：新增暴露该字段的 getter。")
public class JpaWebhookDeliveryStore implements WebhookDeliveryStore {

  private static final Logger LOG = LoggerFactory.getLogger(JpaWebhookDeliveryStore.class);

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final TypeReference<LinkedHashMap<String, String>> HEADERS_TYPE =
      new TypeReference<>() {};

  private final WebhookDeliveryRepository repository;

  public JpaWebhookDeliveryStore(WebhookDeliveryRepository repository) {
    this.repository = repository;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean enqueue(WebhookDelivery delivery) {
    if (delivery == null) {
      return false;
    }
    if (repository.findByRunId(delivery.runId()).isPresent()) {
      return false;
    }
    WebhookDeliveryEntity entity = new WebhookDeliveryEntity();
    entity.setDeliveryId(delivery.deliveryId());
    entity.setRunId(delivery.runId());
    entity.setProjectId(delivery.projectId());
    entity.setEnv(delivery.env());
    entity.setCallbackUrl(delivery.callbackUrl());
    entity.setHeadersJson(writeHeaders(delivery.headers()));
    entity.setPayloadJson(delivery.payloadJson());
    entity.setStatus(delivery.status().name());
    entity.setAttemptCount(delivery.attemptCount());
    entity.setMaxAttempts(delivery.maxAttempts());
    entity.setNextRetryAt(delivery.nextRetryAt());
    entity.setLastHttpStatus(delivery.lastHttpStatus());
    entity.setLastError(delivery.lastError());
    entity.setCreatedAt(delivery.createdAt());
    entity.setUpdatedAt(delivery.updatedAt());
    entity.insertAsNew();
    try {
      repository.saveAndFlush(entity);
      return true;
    } catch (org.springframework.dao.DataAccessException raced) {
      if (!com.qualityos.storage.ConstraintViolations.isConstraintViolation(raced)) {
        throw raced;
      }
      // 并发入队：唯一索引挡住的那一条说明「同一运行已有记录」，按未新建处理。
      LOG.debug(
          "并发入队被唯一索引拦截：runId={}",
          delivery.runId() == null ? "null" : delivery.runId().replaceAll("[\r\n]", "_"));
      return false;
    }
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<WebhookDelivery> find(String deliveryId) {
    if (deliveryId == null || deliveryId.isBlank()) {
      return Optional.empty();
    }
    return repository.findById(deliveryId).map(JpaWebhookDeliveryStore::toDomain);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<WebhookDelivery> findByRunId(String runId) {
    if (runId == null || runId.isBlank()) {
      return Optional.empty();
    }
    return repository.findByRunId(runId).map(JpaWebhookDeliveryStore::toDomain);
  }

  @Override
  @Transactional(readOnly = true)
  public List<WebhookDelivery> list(
      WebhookDeliveryStatus status, String runId, String projectId, String env, int limit) {
    PageRequest page = PageRequest.of(0, Math.max(1, limit));
    String run = (runId == null || runId.isBlank()) ? null : runId;
    List<WebhookDeliveryEntity> rows;
    if (status == null && run == null) {
      rows = repository.findByProjectIdAndEnvOrderByCreatedAtDesc(projectId, env, page);
    } else if (status == null) {
      rows =
          repository.findByRunIdAndProjectIdAndEnvOrderByCreatedAtDesc(run, projectId, env, page);
    } else if (run == null) {
      rows =
          repository.findByStatusAndProjectIdAndEnvOrderByCreatedAtDesc(
              status.name(), projectId, env, page);
    } else {
      rows =
          repository.findByStatusAndRunIdAndProjectIdAndEnvOrderByCreatedAtDesc(
              status.name(), run, projectId, env, page);
    }
    return rows.stream().map(JpaWebhookDeliveryStore::toDomain).toList();
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public List<WebhookDelivery> claimDue(Instant now, int limit, Duration leaseDuration) {
    Instant effectiveNow = now == null ? Instant.now() : now;
    Duration lease = leaseDuration == null ? Duration.ofSeconds(60) : leaseDuration;
    Instant leaseUntil = effectiveNow.plus(lease);
    List<WebhookDeliveryEntity> candidates =
        repository.findDue(effectiveNow, PageRequest.of(0, Math.max(1, limit)));
    List<WebhookDelivery> claimed = new ArrayList<>(candidates.size());
    for (WebhookDeliveryEntity candidate : candidates) {
      if (repository.claim(candidate.getDeliveryId(), effectiveNow, leaseUntil) == 1) {
        candidate.setStatus(WebhookDeliveryStatus.DISPATCHING.name());
        candidate.setNextRetryAt(leaseUntil);
        candidate.setUpdatedAt(effectiveNow);
        claimed.add(toDomain(candidate));
      }
    }
    return claimed;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean claim(String deliveryId, Instant now, Duration leaseDuration) {
    if (deliveryId == null || deliveryId.isBlank()) {
      return false;
    }
    Instant effectiveNow = now == null ? Instant.now() : now;
    Duration lease = leaseDuration == null ? Duration.ofSeconds(60) : leaseDuration;
    return repository.claim(deliveryId, effectiveNow, effectiveNow.plus(lease)) == 1;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean settle(
      String deliveryId,
      int expectedAttemptCount,
      WebhookDeliveryStatus expectedStatus,
      WebhookDeliveryStatus nextStatus,
      int attemptCount,
      Instant nextRetryAt,
      Integer lastHttpStatus,
      String lastError,
      Instant now) {
    if (deliveryId == null || deliveryId.isBlank() || nextStatus == null) {
      return false;
    }
    // expectedStatus 目前只可能是 DISPATCHING（认领是唯一入口）；SQL 里写死前置条件，这里只做参数防御。
    if (expectedStatus != null && expectedStatus != WebhookDeliveryStatus.DISPATCHING) {
      return false;
    }
    return repository.settle(
            deliveryId,
            expectedAttemptCount,
            nextStatus.name(),
            attemptCount,
            nextRetryAt,
            lastHttpStatus,
            lastError,
            now == null ? Instant.now() : now)
        == 1;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean replay(String deliveryId, Instant now) {
    if (deliveryId == null || deliveryId.isBlank()) {
      return false;
    }
    return repository.replay(deliveryId, now == null ? Instant.now() : now) == 1;
  }

  static WebhookDelivery toDomain(WebhookDeliveryEntity entity) {
    return new WebhookDelivery(
        entity.getDeliveryId(),
        entity.getRunId(),
        entity.getProjectId(),
        entity.getEnv(),
        entity.getCallbackUrl(),
        readHeaders(entity.getHeadersJson()),
        entity.getPayloadJson(),
        WebhookDeliveryStatus.valueOf(entity.getStatus()),
        entity.getAttemptCount(),
        entity.getMaxAttempts(),
        entity.getNextRetryAt(),
        entity.getLastHttpStatus(),
        entity.getLastError(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static String writeHeaders(Map<String, String> headers) {
    if (headers == null || headers.isEmpty()) {
      return null;
    }
    try {
      return MAPPER.writeValueAsString(new LinkedHashMap<>(headers));
    } catch (JsonProcessingException failure) {
      throw new IllegalStateException("回调头序列化失败", failure);
    }
  }

  private static Map<String, String> readHeaders(String json) {
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    try {
      return MAPPER.readValue(json, HEADERS_TYPE);
    } catch (JsonProcessingException malformed) {
      // 头是可选装饰：解析失败按「没有自定义头」处理，绝不能因此让整条投递无法结算。
      LOG.warn("回调头 JSON 解析失败（按无自定义头投递）");
      return Map.of();
    }
  }
}

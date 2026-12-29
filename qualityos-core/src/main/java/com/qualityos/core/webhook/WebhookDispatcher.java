package com.qualityos.core.webhook;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.RuntimeContextSnapshot;
import com.qualityos.core.security.SensitiveDataSanitizer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 终态回调的投递器（Transactional Outbox 的消费者，PRD-Q05 / FR-004）。
 *
 * <p>一轮巡检的顺序是固定的，每一步都不可省：
 *
 * <ol>
 *   <li><b>原子认领</b>：{@code PENDING|RETRYING} → {@code DISPATCHING} 并写租约。两次巡检同时跑时只有一个赢，因此同一条记录
 *       不会被发两次；
 *   <li><b>打开作用域</b>：{@code ProjectContextHolder.open(new ProjectContext(projectId,
 *       env))}。投递线程是从共享池里取的， 没有这一步，沙箱校验会用「默认项目」的白名单去判别人的域名；
 *   <li><b>投递前沙箱</b>：再调一次 {@link WebhookUrlValidator}。受理期已经校验过，但白名单可能在两次之间被改小——只在受理期校验
 *       等于把「改小白名单」豁免给了所有已受理的运行；
 *   <li><b>{@code Redirect.NEVER}</b>：任何 {@code 3xx} 都是攻击面（外部地址 302 到内网元数据服务的经典手法），一律判 {@code
 *       FAILED_SANDBOX}，<b>不</b>跟随；
 *   <li><b>结算</b>：{@code DISPATCHING + attempt_count} 做 CAS，避免租约过期后另一线程已重投成功时把结论改回失败。
 * </ol>
 *
 * <p><b>线程纪律</b>：不用 {@code synchronized}（HTTP 调用在里头会钉住虚拟线程）；不注册第二个 {@code TaskDecorator}；
 * 认领后把任务提交给注入的执行器，并显式用 {@link RuntimeContextSnapshot} 传播上下文。单条投递失败只影响它自己。
 */
@edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
    value = "EI_EXPOSE_REP2",
    justification =
        "确认误报：七个参数都是装配根注入的共享协作者（存储 / 校验器 / 签名器 / 配置 / 脱敏器 / 执行器 / 时钟），"
            + "构造注入共享同一引用正是意图；本类不返回它们，也不暴露其内部集合。撤销条件：新增暴露上述字段的 getter。")
public final class WebhookDispatcher implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(WebhookDispatcher.class);

  /** {@code last_error} 的字符上限（放大到 512 是为了容纳一次完整的主机名 + 原因码）。 */
  private static final int ERROR_LIMIT = 512;

  /** HTTP 2xx 下界（成功）。 */
  private static final int HTTP_OK_MIN = 200;

  /** HTTP 2xx 上界（不含）。 */
  private static final int HTTP_OK_MAX_EXCLUSIVE = 300;

  /** HTTP 3xx 下界（重定向：{@code Redirect.NEVER} 下一律拒绝）。 */
  private static final int HTTP_REDIRECT_MIN = 300;

  /** HTTP 3xx 上界（不含）。 */
  private static final int HTTP_REDIRECT_MAX_EXCLUSIVE = 400;

  private final WebhookDeliveryStore store;
  private final WebhookUrlValidator validator;
  private final WebhookSigner signer;
  private final WebhookProperties properties;
  private final SensitiveDataSanitizer sanitizer;
  private final Executor executor;
  private final Clock clock;
  private final HttpClient httpClient;
  private final AtomicBoolean open = new AtomicBoolean(true);
  private final AtomicInteger inFlight = new AtomicInteger();
  private volatile Thread poller;

  /**
   * 完整装配。
   *
   * <p>HTTP 客户端的两个超时都<b>显式</b>设置：{@code HttpClient} 默认没有请求超时，一次握手后卡死的对端能永久占住一条虚拟线程。
   *
   * @param store 投递记录存储
   * @param validator 投递前沙箱校验
   * @param signer HMAC 签名器（未配置密钥时投递失败，而不是发无签名请求）
   * @param properties 配置（退避表、超时、批大小）
   * @param sanitizer 日志与 {@code last_error} 的脱敏器
   * @param executor 投递任务执行器（由装配根提供虚拟线程执行器）
   * @param clock 时钟
   */
  public WebhookDispatcher(
      WebhookDeliveryStore store,
      WebhookUrlValidator validator,
      WebhookSigner signer,
      WebhookProperties properties,
      SensitiveDataSanitizer sanitizer,
      Executor executor,
      Clock clock) {
    this.store = store;
    this.validator = validator;
    this.signer = signer;
    this.properties = properties == null ? WebhookProperties.defaults() : properties;
    this.sanitizer =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
    this.executor = executor;
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.httpClient =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            // 绝不跟随跳转：3xx 由本类显式判 FAILED_SANDBOX。
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(this.properties.connectTimeout())
            .build();
  }

  /** 启动轮询线程（守护虚拟线程；{@link #close()} 会中断它）。 */
  public void start() {
    if (poller != null) {
      return;
    }
    Thread thread =
        Thread.ofVirtual()
            .name("qualityos-webhook-poller")
            .start(
                () -> {
                  while (open.get()) {
                    try {
                      Thread.sleep(properties.pollInterval().toMillis());
                      int dispatched = pollOnce();
                      if (dispatched > 0) {
                        LOG.info("Webhook 投递轮次：dispatched={}", dispatched);
                      }
                    } catch (InterruptedException interrupted) {
                      Thread.currentThread().interrupt();
                      return;
                    } catch (RuntimeException failure) {
                      // 单轮失败不能让轮询线程退出：否则此后所有回调都不再投递，且没有任何报错。
                      LOG.warn("Webhook 投递巡检失败（继续下一轮）：error={}", safe(failure.getMessage()));
                    }
                  }
                });
    this.poller = thread;
  }

  /**
   * 执行一轮巡检：认领到期记录并提交投递任务。
   *
   * <p>公开是为了让测试可以「推一轮」而不是等轮询间隔。生产由 {@link #start()} 的守护线程驱动。
   *
   * @return 本轮认领到的条数
   */
  public int pollOnce() {
    if (!open.get()) {
      return 0;
    }
    Instant now = clock.instant();
    List<WebhookDelivery> claimed =
        store.claimDue(now, properties.batchSize(), properties.claimLease());
    for (WebhookDelivery delivery : claimed) {
      RuntimeContextSnapshot snapshot = RuntimeContextSnapshot.capture();
      inFlight.incrementAndGet();
      try {
        executor.execute(
            snapshot.wrapRunnable(
                () -> {
                  try {
                    dispatch(delivery);
                  } finally {
                    inFlight.decrementAndGet();
                  }
                }));
      } catch (RejectedExecutionException rejected) {
        inFlight.decrementAndGet();
        // 执行器饱和：把认领的租约还回去，下一轮立刻能再看见它。
        settleFailure(delivery, null, "QUEUE_UNAVAILABLE");
      }
    }
    return claimed.size();
  }

  /**
   * 在调用线程里投递一条（测试与 {@code /replay} 的直接触发都走这里）。
   *
   * <p>记录若不是 {@code DISPATCHING}（人工重放后是 {@code PENDING}），先按同一套 CAS 认领再发：结算的前提条件恒为
   * 「本次尝试确实持有它」，否则会出现「发出去了但结论写不进去」。
   */
  public void dispatch(WebhookDelivery delivery) {
    if (delivery == null) {
      return;
    }
    Instant now = clock.instant();
    if (delivery.status() != WebhookDeliveryStatus.DISPATCHING) {
      if (!store.claim(delivery.deliveryId(), now, properties.claimLease())) {
        return;
      }
      delivery = store.find(delivery.deliveryId()).orElse(null);
      if (delivery == null) {
        return;
      }
    }
    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext(delivery.projectId(), delivery.env()))) {
      try {
        validator.validate(delivery.callbackUrl());
      } catch (WebhookSandboxDeniedException denied) {
        settleSandboxDenied(delivery, denied.getMessage());
        return;
      } catch (RuntimeException malformed) {
        // 地址本身不可解析（受理后白名单没变，但地址被写坏了）：按沙箱拒绝同口径处理，绝不发出去。
        settleSandboxDenied(delivery, WebhookSandboxDeniedException.REASON_CODE);
        return;
      }
      performPost(delivery, now);
    }
  }

  private void performPost(WebhookDelivery delivery, Instant now) {
    int attempt = delivery.attemptCount() + 1;
    HttpRequest.Builder builder;
    byte[] body;
    try {
      body = delivery.payloadJson().getBytes(StandardCharsets.UTF_8);
      String signature = signer.sign(now, delivery.payloadJson());
      builder =
          HttpRequest.newBuilder(URI.create(delivery.callbackUrl()))
              .timeout(properties.readTimeout())
              .header("Content-Type", "application/json")
              .header(WebhookSigner.HEADER_DELIVERY_ID, delivery.deliveryId())
              .header(WebhookSigner.HEADER_TIMESTAMP, WebhookSigner.timestampHeader(now))
              .header(WebhookSigner.HEADER_SIGNATURE, signature)
              .POST(HttpRequest.BodyPublishers.ofByteArray(body));
      for (Map.Entry<String, String> header : delivery.headers().entrySet()) {
        builder.header(header.getKey(), header.getValue());
      }
    } catch (IllegalStateException unconfigured) {
      // 未配置签名密钥是部署错误，重试一万次也不会好：直接判死信，且不消耗重试预算
      // （走 settleFailure 会写 RETRYING + 退避，把运维引向接收方而不是自己的配置）。
      settlePermanentFailure(
          delivery,
          unconfigured.getMessage() == null
              ? "SIGNING_SECRET_NOT_CONFIGURED"
              : unconfigured.getMessage());
      return;
    } catch (IllegalArgumentException malformed) {
      settleSandboxDenied(delivery, WebhookSandboxDeniedException.REASON_CODE);
      return;
    }
    HttpResponse<String> response;
    try {
      response =
          httpClient.send(
              builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    } catch (IOException network) {
      settleFailure(delivery, null, describe(network));
      return;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      settleFailure(delivery, null, "INTERRUPTED");
      return;
    } catch (RuntimeException unexpected) {
      settleFailure(delivery, null, describe(unexpected));
      return;
    }
    int status = response.statusCode();
    if (status >= HTTP_OK_MIN && status < HTTP_OK_MAX_EXCLUSIVE) {
      store.settle(
          delivery.deliveryId(),
          delivery.attemptCount(),
          WebhookDeliveryStatus.DISPATCHING,
          WebhookDeliveryStatus.DELIVERED,
          attempt,
          null,
          Integer.valueOf(status),
          null,
          clock.instant());
      LOG.info(
          "Webhook 已送达：deliveryId={} status={} attempt={}",
          safe(delivery.deliveryId()),
          Integer.toString(status),
          Integer.toString(attempt));
      return;
    }
    if (status >= HTTP_REDIRECT_MIN && status < HTTP_REDIRECT_MAX_EXCLUSIVE) {
      // Redirect.NEVER 的真实含义：3xx 之后没有「下一步」，也不该有。当作 SSRF 尝试处理。
      settleSandboxDenied(delivery, "REDIRECT_BLOCKED_" + status);
      return;
    }
    settleFailure(delivery, Integer.valueOf(status), "HTTP_" + status);
  }

  /** 失败结算：还有次数就退避重试，用尽则进死信。 */
  private void settleFailure(WebhookDelivery delivery, Integer httpStatus, String reason) {
    Instant now = clock.instant();
    int attempt = delivery.attemptCount() + 1;
    String error = safe(reason);
    if (attempt >= delivery.maxAttempts()) {
      store.settle(
          delivery.deliveryId(),
          delivery.attemptCount(),
          WebhookDeliveryStatus.DISPATCHING,
          WebhookDeliveryStatus.DEAD_LETTER,
          attempt,
          null,
          httpStatus,
          error,
          now);
      LOG.warn(
          "Webhook 进入死信：deliveryId={} attempt={} reason={}",
          safe(delivery.deliveryId()),
          Integer.toString(attempt),
          error);
      return;
    }
    Duration backoff = properties.backoffAfter(attempt);
    store.settle(
        delivery.deliveryId(),
        delivery.attemptCount(),
        WebhookDeliveryStatus.DISPATCHING,
        WebhookDeliveryStatus.RETRYING,
        attempt,
        now.plus(backoff),
        httpStatus,
        error,
        now);
    LOG.warn(
        "Webhook 投递失败，等待重试：deliveryId={} attempt={} retryIn={}ms reason={}",
        safe(delivery.deliveryId()),
        Integer.toString(attempt),
        Long.toString(backoff.toMillis()),
        error);
  }

  /** 沙箱拒绝：不消耗重试预算（重试也不会让白名单变宽），直接落终态等人工处理。 */
  /**
   * 部署错误类的失败：重试永不可能成功，直接落 {@code DEAD_LETTER}，**不递增 attemptCount** （不消耗重试预算，也不留 {@code RETRYING} +
   * {@code nextRetryAt} 让运维误以为是投递端的问题）。
   */
  private void settlePermanentFailure(WebhookDelivery delivery, String reason) {
    Instant now = clock.instant();
    String error = safe(reason);
    store.settle(
        delivery.deliveryId(),
        delivery.attemptCount(),
        WebhookDeliveryStatus.DISPATCHING,
        WebhookDeliveryStatus.DEAD_LETTER,
        delivery.attemptCount(),
        null,
        null,
        error,
        now);
    LOG.warn(
        "Webhook 因部署配置错误进入死信（不重试）：deliveryId={} reason={}", safe(delivery.deliveryId()), error);
  }

  private void settleSandboxDenied(WebhookDelivery delivery, String reason) {
    Instant now = clock.instant();
    String error = safe(WebhookSandboxDeniedException.REASON_CODE + ": " + reason);
    store.settle(
        delivery.deliveryId(),
        delivery.attemptCount(),
        WebhookDeliveryStatus.DISPATCHING,
        WebhookDeliveryStatus.FAILED_SANDBOX,
        delivery.attemptCount(),
        null,
        null,
        error,
        now);
    LOG.warn("Webhook 被沙箱拦截：deliveryId={} reason={}", safe(delivery.deliveryId()), error);
  }

  /** 失败摘要：脱敏 + CRLF 净化 + 截断。 */
  private String safe(String message) {
    if (message == null || message.isBlank()) {
      return null;
    }
    String text = sanitizer.sanitize(message).text().replaceAll("[\r\n]", "_");
    return text.length() > ERROR_LIMIT ? text.substring(0, ERROR_LIMIT) : text;
  }

  private static String describe(Throwable failure) {
    if (failure == null) {
      return "UNKNOWN";
    }
    String message = failure.getMessage();
    return failure.getClass().getSimpleName() + (message == null ? "" : ": " + message);
  }

  /** 当前在途投递数（测试用来等待收敛）。 */
  public int inFlight() {
    return inFlight.get();
  }

  @Override
  public void close() {
    open.set(false);
    Thread current = poller;
    if (current != null) {
      current.interrupt();
      poller = null;
    }
  }
}

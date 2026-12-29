package com.qualityos.boot.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.qualityos.core.artifact.EvidenceSummaryReader;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.run.RunSummary;
import com.qualityos.core.run.RunSummaryReader;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.core.webhook.WebhookDeliveryStore;
import com.qualityos.core.webhook.WebhookDispatcher;
import com.qualityos.core.webhook.WebhookOutbox;
import com.qualityos.core.webhook.WebhookPayloadBuilder;
import com.qualityos.core.webhook.WebhookSandboxDeniedException;
import com.qualityos.core.webhook.WebhookSigner;
import com.qualityos.core.webhook.WebhookUrlValidator;
import com.qualityos.storage.webhook.JpaWebhookDeliveryStore;
import com.qualityos.storage.webhook.WebhookDeliveryRepository;
import com.qualityos.tool.sandbox.ActionType;
import com.qualityos.tool.sandbox.Sandbox;
import com.qualityos.tool.sandbox.SandboxAction;
import com.qualityos.tool.sandbox.SandboxViolationException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 回调投递的装配根（PRD-Q05）。
 *
 * <p><b>这里是「core 不认识 tool」那条红线的落地处</b>：{@code WebhookDispatcher} 在 {@code qualityos-core}，要达到的
 * {@code Sandbox} 在 {@code qualityos-tool}。core 只声明窄口 {@link WebhookUrlValidator}，真正的 {@code
 * Sandbox.enforce(HTTP_REQUEST)} 在这里装进去。把实现写回 core 会让 ArchUnit 的 {@code core -> tool} 规则立刻变红。
 *
 * <p>投递执行器是<b>独立</b>的虚拟线程执行器，不与 Agent 调用、也不与产物清理共用：一次对端卡死只该拖住它自己那条投递， 不该占掉「跑 Agent」的槽位。它同样不注册第二个
 * {@code TaskDecorator}——上下文由 {@code RuntimeContextSnapshot.wrapRunnable} 在提交时显式捕获。
 */
@Configuration
@EnableConfigurationProperties(WebhookPropertiesBinding.class)
public class WebhookConfiguration {

  private static final Logger LOG = LoggerFactory.getLogger(WebhookConfiguration.class);

  /** 投递线程名前缀。 */
  private static final String THREAD_PREFIX = "qualityos-webhook-";

  /** 启动补偿单批上限。 */
  private static final int CATCH_UP_BATCH = 100;

  /**
   * 回调地址校验：受理期 403，投递期 {@code FAILED_SANDBOX}。
   *
   * <p>沙箱异常翻译成 core 的 {@link WebhookSandboxDeniedException}：{@code GlobalExceptionHandler} 认识后者，
   * 而前者属于 tool 模块——让 Web 层直接认 tool 的异常会把依赖方向倒过来。
   *
   * <p>沙箱缺省一律拒绝（fail-closed）：没有装 {@code Sandbox} 的部署不该「因为没校验就放行」。
   */
  @Bean
  public WebhookUrlValidator webhookUrlValidator(ObjectProvider<Sandbox> sandboxProvider) {
    Sandbox sandbox = sandboxProvider.getIfAvailable();
    return url -> {
      if (url == null || url.isBlank()) {
        throw new IllegalArgumentException("callbackUrl 不能为空");
      }
      if (sandbox == null) {
        throw new WebhookSandboxDeniedException("本部署未装配沙箱，拒绝任何回调地址");
      }
      try {
        sandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, url));
      } catch (SandboxViolationException denied) {
        throw new WebhookSandboxDeniedException("回调地址不在允许连接范围（域名白名单）", denied);
      }
    };
  }

  /** 签名器：密钥为空时拒绝投递，而不是发无签名请求。 */
  @Bean
  public WebhookSigner webhookSigner(WebhookPropertiesBinding binding) {
    return new WebhookSigner(binding.signingSecret());
  }

  /** 投递执行器：每任务一条虚拟线程，来即执行、不积压。 */
  @Bean(destroyMethod = "close")
  public ExecutorService webhookDispatchExecutor() {
    return new ThreadPoolExecutor(
        0,
        Integer.MAX_VALUE,
        60L,
        TimeUnit.SECONDS,
        new SynchronousQueue<>(),
        Thread.ofVirtual().name(THREAD_PREFIX, 0).factory());
  }

  /** 投递记录存储（storage 只提供实现，Bean 在本装配根声明——与 028 / 034 同一先例）。 */
  @Bean
  public WebhookDeliveryStore webhookDeliveryStore(WebhookDeliveryRepository repository) {
    return new JpaWebhookDeliveryStore(repository);
  }

  /** 载荷组装：证据摘要读取口缺失时载荷不带 {@code evidenceSummary}。 */
  @Bean
  public WebhookPayloadBuilder webhookPayloadBuilder(
      ObjectProvider<EvidenceSummaryReader> evidenceProvider) {
    EvidenceSummaryReader reader = evidenceProvider.getIfAvailable();
    return new WebhookPayloadBuilder(reader == null ? EvidenceSummaryReader.NONE : reader);
  }

  /**
   * 终态 Outbox：在终态 CAS 之后写一条待投递记录（幂等，重入只撞唯一索引）。
   *
   * <p>载荷在此固化：之后的重试与人工重放发的都是同一串字节，签名才验得过。
   */
  @Bean
  public WebhookOutbox webhookOutbox(
      WebhookDeliveryStore store,
      WebhookPayloadBuilder payloadBuilder,
      WebhookPropertiesBinding binding,
      ObjectProvider<RunSummaryReader> summaryProvider,
      Clock clock) {
    // 必须**惰性**取摘要读取口：它依赖 RunCoordinator，而 RunCoordinator 正是本 Bean 的消费者；
    // 在工厂方法里提前 getIfAvailable() 会形成 runCoordinator → webhookOutbox → runSummaryReader →
    // runCoordinator 的环。
    return (RunRecord record, JsonNode structuredOutput) -> {
      if (record == null || !record.hasCallback()) {
        return;
      }
      Instant now = clock.instant();
      String deliveryId = newDeliveryId();
      String payload =
          payloadBuilder.build(
              deliveryId,
              record,
              summaryOf(summaryProvider.getIfAvailable(), record),
              structuredOutput);
      if (store.enqueue(pending(record, deliveryId, payload, binding.maxAttempts(), now))) {
        LOG.info(
            "终态回调已入队：deliveryId={} runId={}",
            deliveryId.replaceAll("[\r\n]", "_"),
            record.runId() == null ? "null" : record.runId().replaceAll("[\r\n]", "_"));
      }
    };
  }

  /** 投递器。轮询线程的启停由 {@link WebhookPoller} 管理，构造函数不自动起线程。 */
  @Bean
  public WebhookDispatcher webhookDispatcher(
      WebhookDeliveryStore store,
      WebhookUrlValidator validator,
      WebhookSigner signer,
      WebhookPropertiesBinding binding,
      SensitiveDataSanitizer sanitizer,
      ExecutorService webhookDispatchExecutor,
      Clock clock) {
    return new WebhookDispatcher(
        store,
        validator,
        signer,
        binding.toCoreProperties(),
        sanitizer,
        webhookDispatchExecutor,
        clock);
  }

  /**
   * 启动补偿：终态带 {@code callback_url} 却没有投递记录的行，补建一条。
   *
   * <p>覆盖「终态已落库、回调还没写进去就崩了」的窗口。补偿只补记录、不直接发：投递交给轮询线程， 这样补偿与正常路径共用同一套 CAS、沙箱与退避。
   */
  @Bean
  public ApplicationRunner webhookStartupCatchUp(
      RunStore runStore,
      WebhookDeliveryStore deliveryStore,
      WebhookPayloadBuilder payloadBuilder,
      WebhookPropertiesBinding binding,
      Clock clock,
      ObjectProvider<RunSummaryReader> summaryProvider) {
    return args -> {
      RunSummaryReader summaries = summaryProvider.getIfAvailable();
      int caughtUp = 0;
      java.util.Set<String> attempted = new java.util.HashSet<>();
      // 查询侧已过滤「已有投递记录」的运行：每补建一批，下一轮 page 0 就是新的缺失记录；
      // 单条失败时用 attempted 防止死循环。
      while (true) {
        List<RunRecord> batch = runStore.findTerminalRunsPendingCallback(CATCH_UP_BATCH);
        if (batch.isEmpty()) {
          break;
        }
        int newlyProcessed = 0;
        for (RunRecord record : batch) {
          String runId = record.runId();
          if (runId == null || !attempted.add(runId)) {
            continue;
          }
          newlyProcessed++;
          if (deliveryStore.findByRunId(runId).isPresent()) {
            continue;
          }
          try {
            Instant now = clock.instant();
            String deliveryId = newDeliveryId();
            String payload =
                payloadBuilder.build(deliveryId, record, summaryOf(summaries, record), null);
            if (deliveryStore.enqueue(
                pending(record, deliveryId, payload, binding.maxAttempts(), now))) {
              caughtUp++;
            }
          } catch (RuntimeException failure) {
            // 单条补偿失败不阻断其它记录：下一轮重启还有机会。
            LOG.warn(
                "终态回调启动补偿失败（继续其它运行）：runId={} error={}",
                safe(runId),
                failure.getMessage() == null
                    ? failure.getClass().getSimpleName()
                    : safe(failure.getMessage()));
          }
        }
        if (newlyProcessed == 0) {
          break;
        }
      }
      if (caughtUp > 0) {
        LOG.info("终态回调启动补偿完成：caughtUp={}", caughtUp);
      }
    };
  }

  /** 让投递轮询线程随容器生命周期启停。 */
  @Bean
  public WebhookPoller webhookPoller(WebhookDispatcher dispatcher) {
    return new WebhookPoller(dispatcher);
  }

  private static WebhookDelivery pending(
      RunRecord record, String deliveryId, String payload, int maxAttempts, Instant now) {
    return new WebhookDelivery(
        deliveryId,
        record.runId(),
        record.projectId(),
        record.env(),
        record.callbackUrl(),
        record.callbackHeaders(),
        payload,
        WebhookDeliveryStatus.PENDING,
        0,
        maxAttempts,
        now,
        null,
        null,
        now,
        now);
  }

  /** 读取运行摘要；未装配或读取失败都退化为 {@code null}（载荷里的 usage 计数为 0）。 */
  private static RunSummary summaryOf(RunSummaryReader reader, RunRecord record) {
    if (reader == null) {
      return null;
    }
    try {
      return reader.readByRunId(record.runId());
    } catch (RuntimeException unreadable) {
      return null;
    }
  }

  /** CRLF 净化（保持字面量形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /** 投递标识：{@code whd_} + 20 位小写 hex（与 034 的 ID 口径一致）。 */
  static String newDeliveryId() {
    return "whd_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
  }

  /**
   * 轮询线程的启停。
   *
   * <p>单独一个 Bean 而不是 {@code WebhookDispatcher} 的 {@code @PostConstruct}：轻量单测装配 dispatcher 时不该顺带起一条
   * 永远在跑的守护线程；生产由这个 Bean 显式启动，停机时随容器一起中断它。
   */
  public static final class WebhookPoller implements SmartInitializingSingleton, AutoCloseable {

    private final WebhookDispatcher dispatcher;

    WebhookPoller(WebhookDispatcher dispatcher) {
      this.dispatcher = dispatcher;
    }

    @Override
    public void afterSingletonsInstantiated() {
      dispatcher.start();
    }

    @Override
    public void close() {
      dispatcher.close();
    }
  }
}

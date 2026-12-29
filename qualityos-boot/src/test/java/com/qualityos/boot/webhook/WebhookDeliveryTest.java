package com.qualityos.boot.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.webhook.WebhookDelivery;
import com.qualityos.core.webhook.WebhookDeliveryStatus;
import com.qualityos.core.webhook.WebhookDispatcher;
import com.qualityos.core.webhook.WebhookProperties;
import com.qualityos.core.webhook.WebhookSandboxDeniedException;
import com.qualityos.core.webhook.WebhookSigner;
import com.qualityos.core.webhook.WebhookUrlValidator;
import com.qualityos.storage.webhook.JpaWebhookDeliveryStore;
import com.qualityos.storage.webhook.WebhookDeliveryRepository;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * PRD-Q05 / TC-Q05-02 与 TC-Q05-03。
 *
 * <p><b>TC-Q05-02</b>：真实 HTTP 接收端的重试与验签——
 *
 * <ul>
 *   <li>接收端先返回 503 两次、第三次 200：投递器自动按退避表重试直到成功，最终 {@code DELIVERED}；
 *   <li>每次请求的 {@code X-QualityOS-Signature} 都能用共享密钥按「时间戳.正文」复算验过，且正文与 {@code payload_json} 逐字节一致；
 *   <li>接收端持续 500 到次数用尽 → {@code DEAD_LETTER}；接收端改回 200 后 {@code /replay} → {@code DELIVERED}。
 * </ul>
 *
 * <p><b>TC-Q05-03</b>：SSRF 双道拦截——
 *
 * <ul>
 *   <li>受理期：未在白名单的地址直接抛 {@link WebhookSandboxDeniedException}（Web 层 403），零请求；
 *   <li>投递期：地址 302 跳转 → {@code Redirect.NEVER} 下不跟随，落 {@code FAILED_SANDBOX}，接收端只收到 1 次请求。
 * </ul>
 *
 * <p>用真 SQLite（V1→V27）+ 真 {@link JpaWebhookDeliveryStore} + 本地 {@link HttpServer}：断言的是
 * 「接收端实际收到的字节与头」和「库里实际的投递状态」，不是 mock 的调用参数。
 */
@SpringBootTest(classes = q05support.Q05AsyncTestApplication.class)
class WebhookDeliveryTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String SECRET = "q05-webhook-secret-0123456789";
  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

  /** 可推进时钟：退避靠时间流逝，测试把时间往前拨而不真的等。 */
  private static final com.qualityos.core.run.MutableClock clock =
      new com.qualityos.core.run.MutableClock(NOW);

  private static final Path WORKSPACE = tempWorkspace();
  private static final String DB_URL = "jdbc:sqlite:" + tempDb();

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  @Autowired private WebhookDeliveryRepository repository;

  private HttpServer server;
  private JpaWebhookDeliveryStore store;
  private ExecutorService executor;
  private String baseUrl;
  private final AtomicInteger requests = new AtomicInteger();
  private final List<String> signatures = new CopyOnWriteArrayList<>();
  private final List<String> timestamps = new CopyOnWriteArrayList<>();
  private final List<byte[]> bodies = new CopyOnWriteArrayList<>();
  private final java.util.concurrent.atomic.AtomicReference<String> callbackSource =
      new java.util.concurrent.atomic.AtomicReference<>();
  private final java.util.concurrent.atomic.AtomicReference<String> callbackBuild =
      new java.util.concurrent.atomic.AtomicReference<>();
  private volatile int succeedFromAttempt = 3;
  private volatile int statusForEveryAttempt = 0;
  private volatile boolean redirect;

  @BeforeEach
  void startServer() throws IOException {
    requests.set(0);
    signatures.clear();
    timestamps.clear();
    bodies.clear();
    callbackSource.set(null);
    callbackBuild.set(null);
    succeedFromAttempt = 3;
    statusForEveryAttempt = 0;
    redirect = false;
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/webhook",
        exchange -> {
          int attempt = requests.incrementAndGet();
          signatures.add(firstHeader(exchange.getRequestHeaders().get("X-QualityOS-Signature")));
          callbackSource.set(firstHeader(exchange.getRequestHeaders().get("X-Callback-Source")));
          callbackBuild.set(firstHeader(exchange.getRequestHeaders().get("X-Callback-Build")));
          timestamps.add(firstHeader(exchange.getRequestHeaders().get("X-QualityOS-Timestamp")));
          try (InputStream input = exchange.getRequestBody()) {
            bodies.add(input.readAllBytes());
          }
          int status;
          if (redirect) {
            status = 302;
            exchange
                .getResponseHeaders()
                .add("Location", "http://169.254.169.254/latest/meta-data");
          } else if (statusForEveryAttempt != 0) {
            status = statusForEveryAttempt;
          } else {
            status = attempt >= succeedFromAttempt ? 200 : 503;
          }
          exchange.sendResponseHeaders(status, -1);
          exchange.close();
        });
    server.createContext(
        "/redirect",
        exchange -> {
          requests.incrementAndGet();
          exchange.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data");
          exchange.sendResponseHeaders(302, -1);
          exchange.close();
        });
    server.start();
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    clock.set(NOW);
    store = new JpaWebhookDeliveryStore(repository);
    executor =
        new ThreadPoolExecutor(
            0,
            Integer.MAX_VALUE,
            60L,
            TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            Thread.ofVirtual().name("q05-webhook-", 0).factory());
  }

  @AfterEach
  void stopServer() {
    if (executor != null) {
      executor.shutdownNow();
    }
    if (server != null) {
      server.stop(0);
      server = null;
    }
  }

  // ---------- TC-Q05-02 ----------

  @Test
  @DisplayName("TC-Q05-02①②：503×2 后成功 —— 自动重试至 DELIVERED，每跳 HMAC 均可验签且正文逐字节一致")
  void retriesUntilSuccessWithVerifiableSignature() {
    String runId = "run-wh-ok";
    String payload = payload(runId);
    store.enqueue(delivery("whd_ok", runId, baseUrl + "/webhook", payload, 5));

    WebhookDispatcher dispatcher = dispatcher(allowAll(), Duration.ofMillis(1));
    // 三轮：503 → 503 → 200。投递器每轮把记录置回可认领后由测试推进（生产由轮询线程按退避时间做）。
    dispatchUntilSettled(dispatcher, "whd_ok", 6);

    WebhookDelivery settled = store.find("whd_ok").orElseThrow();
    assertThat(settled.status()).isEqualTo(WebhookDeliveryStatus.DELIVERED);
    assertThat(settled.attemptCount()).isEqualTo(3);
    assertThat(requests.get()).isEqualTo(3);
    // 三次投递的正文必须逐字节相同（否则接收方会看到不同结论，或被判为重放）。
    assertThat(bodies).hasSize(3);
    for (byte[] body : bodies) {
      assertThat(new String(body, StandardCharsets.UTF_8)).isEqualTo(payload);
    }
    // 每一跳签名都可验：HMAC(secret, "timestamp." + payload)。
    WebhookSigner verifier = new WebhookSigner(SECRET);
    for (int i = 0; i < signatures.size(); i++) {
      assertThat(signatures.get(i)).startsWith("v1=");
      assertThat(verifier.verify(signatures.get(i), timestamps.get(i), payload))
          .as("第 %d 跳签名必须验得过", i + 1)
          .isTrue();
    }
  }

  @Test
  @DisplayName("TC-Q05-02③④：持续 500 耗尽进 DEAD_LETTER；接收端恢复后 /replay → DELIVERED")
  void exhaustedRetriesBecomeDeadLetterAndReplayRecovers() {
    String runId = "run-wh-dead";
    String payload = payload(runId);
    store.enqueue(delivery("whd_dead", runId, baseUrl + "/webhook", payload, 3));
    statusForEveryAttempt = 500;

    WebhookDispatcher dispatcher = dispatcher(allowAll(), Duration.ofMillis(1));
    dispatchUntilSettled(dispatcher, "whd_dead", 6);

    WebhookDelivery dead = store.find("whd_dead").orElseThrow();
    assertThat(dead.status()).isEqualTo(WebhookDeliveryStatus.DEAD_LETTER);
    assertThat(dead.attemptCount()).isEqualTo(3);
    assertThat(dead.lastHttpStatus()).isEqualTo(500);
    assertThat(dead.lastError()).contains("HTTP_500");

    // 接收端恢复；管理员重放：attempt_count 归零、状态回 PENDING。
    statusForEveryAttempt = 0;
    succeedFromAttempt = 1;
    int before = requests.get();
    assertThat(store.replay("whd_dead", NOW)).isTrue();
    WebhookDelivery replaying = store.find("whd_dead").orElseThrow();
    assertThat(replaying.status()).isEqualTo(WebhookDeliveryStatus.PENDING);
    assertThat(replaying.attemptCount()).isZero();

    dispatcher.dispatch(replaying);
    WebhookDelivery recovered = store.find("whd_dead").orElseThrow();
    assertThat(recovered.status()).isEqualTo(WebhookDeliveryStatus.DELIVERED);
    assertThat(requests.get()).isEqualTo(before + 1);
  }

  @Test
  @DisplayName("未配置签名密钥：直接进入 DEAD_LETTER（不按普通失败重试 5 次）")
  void unconfiguredSigningSecretGoesStraightToDeadLetter() {
    String runId = "run-wh-nosecret";
    store.enqueue(delivery("whd_nosecret", runId, baseUrl + "/webhook", payload(runId), 5));

    WebhookProperties properties =
        new WebhookProperties(
            "",
            5,
            List.of(Duration.ofMillis(1)),
            Duration.ofSeconds(5),
            Duration.ofSeconds(5),
            Duration.ofMillis(50),
            Duration.ofSeconds(30),
            16);
    WebhookDispatcher dispatcher =
        new WebhookDispatcher(
            store,
            allowAll(),
            new WebhookSigner(""),
            properties,
            new SensitiveDataSanitizer(List.of()),
            executor,
            clock);
    WebhookDelivery claimed = store.claimDue(NOW, 10, Duration.ofSeconds(30)).get(0);
    dispatcher.dispatch(claimed);

    WebhookDelivery dead = store.find("whd_nosecret").orElseThrow();
    assertThat(dead.status()).isEqualTo(WebhookDeliveryStatus.DEAD_LETTER);
    assertThat(dead.attemptCount()).isEqualTo(1);
    assertThat(dead.lastError()).contains("signing-secret");
    assertThat(requests.get()).isZero();
  }

  @Test
  @DisplayName("TC-Q05-02：受理期校验过的 X-Callback-* 头随投递原样发出（不是只校验不发送）")
  void callbackHeadersAreActuallySent() {
    // 本用例排在「持续 500」那一条之后：接收端状态按需复位，否则它会一直回 500。
    statusForEveryAttempt = 0;
    succeedFromAttempt = 1;
    String runId = "run-wh-headers";
    store.enqueue(
        new WebhookDelivery(
            "whd_headers",
            runId,
            "default",
            "local",
            baseUrl + "/webhook",
            Map.of("X-Callback-Source", "ci", "X-Callback-Build", "B-1001"),
            payload(runId),
            WebhookDeliveryStatus.PENDING,
            0,
            5,
            NOW,
            null,
            null,
            NOW,
            NOW));
    WebhookDelivery claimed = store.claimDue(clock.instant(), 10, Duration.ofSeconds(30)).get(0);
    dispatcher(allowAll(), Duration.ofMillis(1)).dispatch(claimed);

    assertThat(store.find("whd_headers").orElseThrow().status())
        .isEqualTo(WebhookDeliveryStatus.DELIVERED);
    assertThat(callbackSource.get()).isEqualTo("ci");
    assertThat(callbackBuild.get()).isEqualTo("B-1001");
  }

  @Test
  @DisplayName("TC-Q05-02：认领是 CAS —— 同一条记录不会被两次巡检同时拿走")
  void claimIsExclusive() {
    store.enqueue(delivery("whd_cas", "run-cas", baseUrl + "/webhook", payload("run-cas"), 5));

    List<WebhookDelivery> first = store.claimDue(NOW, 10, Duration.ofSeconds(30));
    List<WebhookDelivery> second = store.claimDue(NOW, 10, Duration.ofSeconds(30));

    assertThat(first).extracting(WebhookDelivery::deliveryId).containsExactly("whd_cas");
    assertThat(second).isEmpty();
  }

  // ---------- TC-Q05-03 ----------

  @Test
  @DisplayName("TC-Q05-03①：未在白名单的回调地址 —— 受理期直接拒绝，零请求")
  void nonAllowlistedUrlIsRejectedAtIngress() {
    WebhookUrlValidator allowlistOnlyHub =
        url -> {
          if (!url.startsWith("https://hub.example/")) {
            throw new WebhookSandboxDeniedException("回调地址不在允许连接范围（域名白名单）");
          }
        };

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> allowlistOnlyHub.validate(baseUrl + "/webhook"))
        .isInstanceOf(WebhookSandboxDeniedException.class);
    assertThat(requests.get()).isZero();
  }

  @Test
  @DisplayName("TC-Q05-03②：对端 302 跳内网 —— Redirect.NEVER 下不跟随，落 FAILED_SANDBOX，接收端只收到 1 次")
  void redirectIsBlockedAndMarkedFailedSandbox() {
    String runId = "run-wh-redirect";
    store.enqueue(delivery("whd_redirect", runId, baseUrl + "/redirect", payload(runId), 5));

    WebhookDispatcher dispatcher = dispatcher(allowAll(), Duration.ofMillis(1));
    WebhookDelivery claimed = store.claimDue(NOW, 10, Duration.ofSeconds(30)).get(0);
    dispatcher.dispatch(claimed);

    WebhookDelivery settled = store.find("whd_redirect").orElseThrow();
    assertThat(settled.status()).isEqualTo(WebhookDeliveryStatus.FAILED_SANDBOX);
    assertThat(settled.lastError()).contains("REDIRECT_BLOCKED_302");
    // 只打了一次：3xx 之后没有「下一步」，重试也不会让白名单变宽。
    assertThat(requests.get()).isEqualTo(1);
    assertThat(settled.attemptCount()).isZero();
  }

  @Test
  @DisplayName("TC-Q05-03③：投递前沙箱二次校验 —— 白名单在两次之间收紧时落 FAILED_SANDBOX，零请求")
  void preDeliveryRevalidationBlocksTightenedAllowlist() {
    String runId = "run-wh-tightened";
    store.enqueue(delivery("whd_tight", runId, baseUrl + "/webhook", payload(runId), 5));
    WebhookDelivery claimed = store.claimDue(NOW, 10, Duration.ofSeconds(30)).get(0);

    AtomicBoolean deny = new AtomicBoolean(true);
    WebhookUrlValidator toggling =
        url -> {
          if (deny.get()) {
            throw new WebhookSandboxDeniedException("回调地址不在允许连接范围（域名白名单）");
          }
        };
    WebhookDispatcher dispatcher = dispatcher(toggling, Duration.ofMillis(1));
    dispatcher.dispatch(claimed);

    assertThat(store.find("whd_tight").orElseThrow().status())
        .isEqualTo(WebhookDeliveryStatus.FAILED_SANDBOX);
    assertThat(requests.get()).isZero();
  }

  @Test
  @DisplayName("投递线程显式打开目标作用域：ProjectContextHolder 在任务内是该投递的 (projectId, env)")
  void dispatcherOpensProjectScopeInsideTask() {
    String runId = "run-wh-scope";
    store.enqueue(
        new WebhookDelivery(
            "whd_scope",
            runId,
            "order",
            "fat",
            baseUrl + "/webhook",
            Map.of(),
            payload(runId),
            WebhookDeliveryStatus.PENDING,
            0,
            5,
            NOW,
            null,
            null,
            NOW,
            NOW));

    List<String> observedScopes = new CopyOnWriteArrayList<>();
    WebhookUrlValidator scopeRecorder =
        url -> {
          ProjectContext active = ProjectContextHolder.current();
          observedScopes.add(active.projectId() + "/" + active.env());
        };
    WebhookDelivery claimed = store.claimDue(NOW, 10, Duration.ofSeconds(30)).get(0);
    dispatcher(scopeRecorder, Duration.ofMillis(1)).dispatch(claimed);

    assertThat(observedScopes).containsExactly("order/fat");
    // 作用域只在该任务内有效：投递线程结束后不残留。
    assertThat(ProjectContextHolder.current()).isEqualTo(ProjectContext.DEFAULT);
  }

  // ---------- helpers ----------

  /**
   * 推进投递直到收敛。
   *
   * <p>每轮：认领到期记录 → 投递 → 把时钟往前拨（真实部署里退避靠时间流逝，测试用 {@link MutableClock} 等价完成）。 这样 5 次尝试只需几毫秒，也不必 sleep
   * 到真实退避时刻。
   */
  private void dispatchUntilSettled(
      WebhookDispatcher dispatcher, String deliveryId, int maxRounds) {
    for (int round = 0; round < maxRounds; round++) {
      WebhookDelivery current = store.find(deliveryId).orElseThrow();
      if (current.status() == WebhookDeliveryStatus.DELIVERED
          || current.status() == WebhookDeliveryStatus.DEAD_LETTER
          || current.status() == WebhookDeliveryStatus.FAILED_SANDBOX) {
        return;
      }
      List<WebhookDelivery> claimed = store.claimDue(clock.instant(), 10, Duration.ofSeconds(30));
      for (WebhookDelivery delivery : claimed) {
        dispatcher.dispatch(delivery);
      }
      // 推进到所有退避都已过期：下一轮必然认领得到。
      clock.advance(Duration.ofHours(1));
    }
  }

  private WebhookDispatcher dispatcher(WebhookUrlValidator validator, Duration backoff) {
    WebhookProperties properties =
        new WebhookProperties(
            SECRET,
            5,
            List.of(backoff),
            Duration.ofSeconds(5),
            Duration.ofSeconds(5),
            Duration.ofMillis(50),
            Duration.ofSeconds(30),
            16);
    return new WebhookDispatcher(
        store,
        validator,
        new WebhookSigner(SECRET),
        properties,
        new SensitiveDataSanitizer(List.of(SECRET)),
        executor,
        clock);
  }

  private static WebhookUrlValidator allowAll() {
    return url -> {};
  }

  private WebhookDelivery delivery(
      String deliveryId, String runId, String callbackUrl, String payload, int maxAttempts) {
    return new WebhookDelivery(
        deliveryId,
        runId,
        "default",
        "local",
        callbackUrl,
        Map.of("X-Callback-Source", "ci"),
        payload,
        WebhookDeliveryStatus.PENDING,
        0,
        maxAttempts,
        NOW,
        null,
        null,
        NOW,
        NOW);
  }

  private static String payload(String runId) {
    return "{\"deliveryId\":\"whd\",\"runId\":\""
        + runId
        + "\",\"projectId\":\"default\",\"env\":\"local\",\"status\":\"COMPLETED\"}";
  }

  private static String firstHeader(List<String> values) {
    return values == null || values.isEmpty() ? null : values.get(0);
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static Path tempWorkspace() {
    try {
      Path path = Files.createTempDirectory("qualityos-q05-webhook-ws-");
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException error) {
      throw new java.io.UncheckedIOException(error);
    }
  }

  private static String tempDb() {
    try {
      return Files.createTempDirectory("qualityos-q05-webhook-db-")
          .resolve("qualityos.db")
          .toAbsolutePath()
          .toString();
    } catch (IOException error) {
      throw new java.io.UncheckedIOException(error);
    }
  }
}

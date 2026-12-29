package com.qualityos.boot.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.artifact.ArtifactConflictException;
import com.qualityos.core.artifact.ArtifactIds;
import com.qualityos.core.run.AsyncRunRequest;
import com.qualityos.core.run.AsyncRunService;
import com.qualityos.core.run.AsyncRunSubmitResult;
import com.qualityos.core.run.AsyncRunThrottledException;
import com.qualityos.core.run.RunBudgetPolicy;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunRecord;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunStore;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.session.SessionManager.OpenIntent;
import com.qualityos.core.tool.ToolExecutionMode;
import com.qualityos.storage.ToolInvocation;
import com.qualityos.storage.ToolInvocationRepository;
import com.qualityos.storage.webhook.WebhookDeliveryRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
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
 * PRD-Q05 / TC-Q05-01 与 TC-Q05-04。
 *
 * <p><b>TC-Q05-01</b>：异步受理的幂等语义与长轮次执行——
 *
 * <ul>
 *   <li>同键同体并发两次：一次 {@code replayed=false}（202）、一次 {@code true}（200），{@code runId} 相同， 库里只有一条运行行；
 *   <li>同键改体：409（{@code ArtifactConflictException}）；
 *   <li>超服务端封顶（timeout / maxIterations）：400 语义（{@link IllegalArgumentException}），<b>零运行行</b>；
 *   <li>{@code maxIterations=15} 的运行跑满 12 轮只读工具后 {@code COMPLETED}，审计工具调用 12 条且全是 {@code
 *       REAL}，心跳被刷新。
 * </ul>
 *
 * <p><b>TC-Q05-04</b>：心跳对账——真实 SQLite 里写心跳过期 / 新鲜 / 带回调三条 {@code RUNNING}，启动对账只收敛前两类中 心跳过期的那些，并为带
 * {@code callbackUrl} 的那条补建一条 {@code PENDING} 投递记录。
 *
 * <p>用<b>真 SQLite</b>（V1→V27 全量迁移）+ 真装配的 {@code AsyncRunService} / {@code RunCoordinator} / {@code
 * RunStore}；断言的是库里真正的行，而不是 mock 的调用参数。
 */
@SpringBootTest(classes = q05support.Q05AsyncTestApplication.class)
class AsyncLongRunAndWatchdogTest {

  private static final Path WORKSPACE = tempWorkspace();
  private static final String DB_URL = "jdbc:sqlite:" + tempDb();
  private static final String PROFILE = "q05-agent";
  private static final String ENTRY = "web_async";

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    // 与生产同口径（WAL + 5s busy_timeout）：本类的用例共享一个上下文，后台异步运行在用例切换时可能仍在写库。
    registry.add(
        "spring.datasource.url", () -> DB_URL + "?transaction_mode=IMMEDIATE&foreign_keys=on");
    registry.add("spring.datasource.hikari.data-source-properties.journal_mode", () -> "WAL");
    registry.add("spring.datasource.hikari.data-source-properties.busy_timeout", () -> "5000");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  @Autowired private AsyncRunService asyncRunService;
  @Autowired private RunCoordinator coordinator;
  @Autowired private com.qualityos.core.run.MutableClock clock;
  @Autowired private RunStore runStore;
  @Autowired private SessionManager sessionManager;
  @Autowired private ToolInvocationRepository toolInvocations;
  @Autowired private com.qualityos.storage.RunRepository runRepository;
  @Autowired private AgentService agentService;
  @Autowired private RunBudgetPolicy budgetPolicy;
  @Autowired private WebhookDeliveryRepository webhookDeliveries;

  private ExecutorService callers;
  private PrincipalContext.Scope principalScope;
  private final List<String> outboxRuns = new java.util.concurrent.CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    callers = Executors.newVirtualThreadPerTaskExecutor();
    principalScope =
        PrincipalContext.open(new Principal("qa-engineer", PrincipalType.USER, Set.of(), Set.of()));
    outboxRuns.clear();
  }

  @AfterEach
  void tearDown() {
    if (principalScope != null) {
      principalScope.close();
      principalScope = null;
    }
    callers.shutdownNow();
  }

  // ---------- TC-Q05-01 ----------

  @Test
  @DisplayName("TC-Q05-01①②：同键同体并发只产生一条运行（202/200），同键改体 409")
  void concurrentIdempotentSubmissionsShareOneRun() throws Exception {
    String key = uniqueKey("concurrent");
    AsyncRunRequest first = request(key, hash("payload-a"), 60, 5, null, "mr-1");

    Future<AsyncRunSubmitResult> left = callers.submit(() -> submit(first));
    Future<AsyncRunSubmitResult> right = callers.submit(() -> submit(first));
    AsyncRunSubmitResult a = left.get(60, TimeUnit.SECONDS);
    AsyncRunSubmitResult b = right.get(60, TimeUnit.SECONDS);

    assertThat(a.runId()).isEqualTo(b.runId());
    assertThat(List.of(a.replayed(), b.replayed()))
        .as("一次新受理（202）、一次幂等重放（200）")
        .containsExactlyInAnyOrder(false, true);
    assertThat(runStore.findByIdempotencyKey("default", "local", key))
        .isPresent()
        .get()
        .extracting(RunRecord::runId)
        .isEqualTo(a.runId());

    AsyncRunRequest changed = request(key, hash("payload-b"), 60, 5, null, "mr-1");
    assertThatThrownBy(() -> submit(changed))
        .isInstanceOf(ArtifactConflictException.class)
        .hasMessageContaining("Idempotency-Key");

    // 收尾：本用例受理的运行会在后台继续跑，必须等它真正终态，否则下一个用例会与它的写库撞车
    // （SQLite WAL 下表现为 SQLITE_BUSY_SNAPSHOT）。
    awaitTerminal(a.runId(), Duration.ofSeconds(60));
  }

  @Test
  @DisplayName("TC-Q05-01③：超服务端封顶（timeout 1801 / maxIterations 51）一律拒绝，零运行行")
  void overCapRequestsAreRejectedBeforeAnyRunRow() {
    long before = countRuns();

    assertThatThrownBy(
            () -> submit(request(uniqueKey("over-timeout"), hash("x"), 1801, 3, null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("timeoutSeconds");
    assertThatThrownBy(() -> submit(request(uniqueKey("over-iter"), hash("y"), 60, 51, null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("maxIterations");
    // 0 秒同样非法（不能靠「0 就是没配」绕过封顶）。
    assertThatThrownBy(
            () -> submit(request(uniqueKey("zero-timeout"), hash("z"), 0, 3, null, null)))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(countRuns()).isEqualTo(before);
  }

  @Test
  @DisplayName("TC-Q05-01④：12 轮只读工具跑满后 COMPLETED，审计 12 条 REAL，心跳被刷新")
  void twelveIterationRunCompletesWithHeartbeat() {
    AsyncRunSubmitResult result =
        submit(request(uniqueKey("twelve"), hash("twelve"), 120, 15, null, "build-12"));
    assertThat(result.replayed()).isFalse();
    assertThat(result.status()).isEqualTo(RunStatus.ACCEPTED);

    // 受理时就会写一次 heartbeatAt（= acceptedAt），所以「非 null」证明不了心跳机制在工作。
    // 而 12 轮 mock 只跑百毫秒级，短于心跳间隔，「跑完后严格晚于受理时刻」也不成立——
    // 那是拿运行时长赌心跳周期，在不同机器上会随机红。改为直接驱动 refreshHeartbeats()：
    // 推进时钟跨过一个间隔后调用一次，断言该运行的 heartbeat_at 被推到了新时刻。
    java.time.Instant heartbeatAtAccept =
        runStore.findById(result.runId()).orElseThrow().heartbeatAt();
    assertThat(heartbeatAtAccept).as("受理即写初始心跳").isNotNull();

    RunRecord finished = awaitTerminal(result.runId(), Duration.ofSeconds(90));
    assertThat(finished.status()).as("12 轮必须真的跑完（旧上限 10 轮会在这里失败）").isEqualTo(RunStatus.COMPLETED);
    assertThat(finished.maxIterations()).isEqualTo(15);
    assertThat(finished.timeoutSeconds()).isEqualTo(120);
    assertThat(finished.externalRef()).isEqualTo("build-12");

    List<ToolInvocation> calls = toolInvocationsOf(result.runId());
    assertThat(calls).hasSize(12);
    assertThat(calls)
        .allSatisfy(
            call -> {
              assertThat(call.getToolName()).isEqualTo("echo_probe");
              assertThat(call.getExecutionMode()).isEqualTo(ToolExecutionMode.REAL.name());
              assertThat(call.isSuccess()).isTrue();
            });
  }

  @Test
  @DisplayName("TC-Q05-01⑥：refreshHeartbeats 跨过一个间隔后把在跑运行的 heartbeat_at 推到新时刻（不赌运行时长）")
  void heartbeatIsRefreshedAcrossOneInterval() {
    // 制造一条真实的 RUNNING 行：受理后由协调器自己登记 active，这里用真实异步提交拿到它。
    AsyncRunSubmitResult submitted =
        submit(request(uniqueKey("hb-refresh"), hash("hb-refresh"), 120, 15, null, null));
    assertThat(submitted.status()).isEqualTo(RunStatus.ACCEPTED);
    Instant before = runStore.findById(submitted.runId()).orElseThrow().heartbeatAt();
    assertThat(before).as("受理即写初始心跳").isNotNull();

    // 心跳间隔在测试装配里是 200ms；推过它再驱动一次，才能证明「机制生效」而不是「受理时那一次」。
    clock.advance(Duration.ofSeconds(1));
    coordinator.refreshHeartbeats();

    Instant after = runStore.findById(submitted.runId()).orElseThrow().heartbeatAt();
    assertThat(after).as("跨过心跳间隔后 refreshHeartbeats 必须把 heartbeat_at 推到新时刻").isAfter(before);

    // 清理：等它自然收尾，避免影响同一上下文里的其它用例。
    awaitTerminal(submitted.runId(), Duration.ofSeconds(90));
  }

  @Test
  @DisplayName("TC-Q05-01⑤：受理期校验过的 X-Callback-* 头随运行持久化，终态回调原样带上")
  void callbackHeadersSurviveToDelivery() throws Exception {
    java.util.Map<String, String> headers =
        java.util.Map.of("X-Callback-Source", "ci", "X-Callback-Build", "B-1001");
    AsyncRunSubmitResult result =
        asyncRunService.submit(
            session(),
            new AsyncRunRequest(
                uniqueKey("cb-headers"),
                hash("cb-headers"),
                PROFILE,
                "跑一遍回归",
                60,
                3,
                "https://hub.example/webhooks/qualityos",
                headers,
                "mr-1",
                null),
            ENTRY,
            null);

    RunRecord record = runStore.findById(result.runId()).orElseThrow();
    assertThat(record.callbackHeaders())
        .as("头必须随运行行持久化：重启后的补偿也要按原样投递")
        .containsExactlyInAnyOrderEntriesOf(headers);
    // 落库后再读一次：验证 JSON 列往返（不是只存在内存里）。
    assertThat(runStore.findById(result.runId()).orElseThrow().callbackHeaders())
        .isEqualTo(headers);

    awaitTerminal(result.runId(), Duration.ofSeconds(60));
  }

  @Test
  @DisplayName("执行器拒绝：回滚运行行并释放槽位，不落 FAILED、不建回调投递")
  void executorRejectionRollsBackRunRowWithoutCallback() {
    long runsBefore = countRuns();
    long deliveriesBefore = webhookDeliveries.count();
    Executor rejecting =
        command -> {
          throw new RejectedExecutionException("saturated");
        };
    AsyncRunService rejectingService =
        new AsyncRunService(
            agentService, coordinator, runStore, budgetPolicy, rejecting, coordinator.clock());
    String key = uniqueKey("executor-rejected");
    AsyncRunRequest request =
        request(
            key, hash("rejected"), 60, 3, "https://hub.example/webhooks/qualityos", "mr-rejected");

    assertThatThrownBy(() -> rejectingService.submit(session(), request, ENTRY, null))
        .isInstanceOf(AsyncRunThrottledException.class);

    assertThat(runStore.findByIdempotencyKey("default", "local", key))
        .as("返回 429 前必须回滚运行行，否则同键重试会复用一条已死运行")
        .isEmpty();
    assertThat(countRuns()).isEqualTo(runsBefore);
    assertThat(webhookDeliveries.count()).as("执行器拒绝不得触发终态回调").isEqualTo(deliveriesBefore);
    assertThat(rejectingService.availableGlobalPermits())
        .isEqualTo(budgetPolicy.maxConcurrentAsyncGlobal());
    assertThat(rejectingService.availableProjectPermits("default"))
        .isEqualTo(budgetPolicy.maxConcurrentAsyncPerProject());
  }

  // ---------- TC-Q05-04 ----------

  @Test
  @DisplayName("TC-Q05-04：心跳过期的 RUNNING 收敛为 FAILED(RESTART_INTERRUPTED) + 补建回调；心跳新鲜的不动")
  void startupReconciliationUsesHeartbeatAndEnqueuesCallback() {
    // 与协调器共用同一个（可推进）时钟：否则这里用 Instant.now() 写数据、reconciler 用
    // coordinator.clock() 算 cutoff，两边基准不同，用例会随机器时间漂移而随机红。
    Instant now = clock.instant();
    String orphanId = "run-q05-orphan-" + tag();
    String freshId = "run-q05-fresh-" + tag();
    String callbackRunId = "run-q05-cb-" + tag();
    insertRunning(orphanId, now.minusSeconds(600), null);
    insertRunning(freshId, now.minusSeconds(2), null);
    insertRunning(callbackRunId, now.minusSeconds(600), "https://hub.example/webhooks/qualityos");

    RunStartupReconciler reconciler =
        new RunStartupReconciler(
            runStore,
            coordinator.clock(),
            Duration.ofSeconds(60),
            (record, structuredOutput) -> outboxRuns.add(record.runId()));
    reconciler.run(null);

    RunRecord orphan = runStore.findById(orphanId).orElseThrow();
    assertThat(orphan.status()).isEqualTo(RunStatus.FAILED);
    assertThat(orphan.terminalReason()).isEqualTo("RESTART_INTERRUPTED");
    assertThat(runStore.findById(freshId).orElseThrow().status())
        .as("心跳新鲜：可能是另一实例持有，不能误杀")
        .isEqualTo(RunStatus.RUNNING);

    assertThat(outboxRuns)
        .as("只有带 callbackUrl 的孤儿需要补建回调")
        .contains(callbackRunId)
        .doesNotContain(orphanId, freshId);
  }

  // ---------- helpers ----------

  private static final AtomicInteger SEQ = new AtomicInteger();

  private static String tag() {
    return Integer.toString(SEQ.incrementAndGet());
  }

  private static String uniqueKey(String prefix) {
    return prefix + "-" + tag();
  }

  private AsyncRunSubmitResult submit(AsyncRunRequest request) {
    return asyncRunService.submit(session(), request, ENTRY, null);
  }

  /**
   * 每次调用都开一条**全新会话**。
   *
   * <p>本类的用例共享同一 Spring 上下文；若用粘性会话，上一次运行留下的工具历史会被脚本化模型当成「本轮已完成」， 12 轮用例会提前收尾（实测只跑出 9
   * 轮）。会话隔离是脚本判定正确的前提，不是测试技巧。
   */
  private Session session() {
    return sessionManager.open("web", "qa-engineer", PROFILE, OpenIntent.NEW);
  }

  private AsyncRunRequest request(
      String key,
      String hash,
      Integer timeoutSeconds,
      Integer maxIterations,
      String callbackUrl,
      String externalRef) {
    return new AsyncRunRequest(
        key,
        hash,
        PROFILE,
        "跑一遍回归",
        timeoutSeconds,
        maxIterations,
        callbackUrl,
        Map.of(),
        externalRef,
        null);
  }

  private RunRecord awaitTerminal(String runId, Duration timeout) {
    Instant deadline = Instant.now().plus(timeout);
    while (Instant.now().isBefore(deadline)) {
      RunRecord record = runStore.findById(runId).orElse(null);
      if (record != null && record.status().isTerminal()) {
        return record;
      }
      sleep(20);
    }
    return runStore.findById(runId).orElseThrow();
  }

  private long countRuns() {
    return runRepository.count();
  }

  private List<ToolInvocation> toolInvocationsOf(String runId) {
    return toolInvocations.findAll().stream().filter(row -> runId.equals(row.getRunId())).toList();
  }

  private void insertRunning(String runId, Instant heartbeat, String callbackUrl) {
    runStore.insert(
        new RunRecord(
            runId,
            "web:qa-engineer:" + PROFILE,
            null,
            PROFILE,
            ENTRY,
            RunMode.NORMAL,
            "qa-engineer",
            "trace-" + runId,
            RunStatus.RUNNING,
            null,
            null,
            false,
            1,
            heartbeat.minusSeconds(30),
            heartbeat.minusSeconds(30),
            heartbeat.plusSeconds(600),
            null,
            heartbeat.minusSeconds(30),
            null,
            null,
            "default",
            "local",
            "K-" + runId,
            hash(runId),
            callbackUrl,
            "ref-" + runId,
            heartbeat,
            Integer.valueOf(600),
            Integer.valueOf(20),
            java.util.Map.of()));
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static String hash(String value) {
    return ArtifactIds.sha256Hex(value.getBytes(StandardCharsets.UTF_8));
  }

  private static Path tempWorkspace() {
    try {
      Path path = Files.createTempDirectory("qualityos-q05-async-ws-");
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  private static String tempDb() {
    try {
      return Files.createTempDirectory("qualityos-q05-async-db-")
          .resolve("qualityos.db")
          .toAbsolutePath()
          .toString();
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }
}

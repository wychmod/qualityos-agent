package com.qualityos.core.run;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.artifact.ArtifactConflictException;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.tool.ToolGrant;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 异步长任务受理与执行（PRD-Q05 / FR-001、FR-002）。
 *
 * <p>四项顺序<b>不可调换</b>：
 *
 * <ol>
 *   <li><b>预算封顶</b>：超限 400，且发生在任何写库之前；
 *   <li><b>幂等判定</b>：同键同摘要 → 200 返回已有运行；同键不同摘要 → 409。这一步在并发闸门<b>之前</b>—— 把限流放在前面，CI
 *       的重试风暴会把本该幂等返回的请求打成 429；
 *   <li><b>并发闸门</b>：先全局后按项目 {@link Semaphore#tryAcquire()}，拿不到 429 + {@code Retry-After}；
 *   <li><b>受理并提交</b>：落 {@code ACCEPTED} 行，再把「跑 Agent」提交给有界虚拟线程执行器。
 * </ol>
 *
 * <p><b>不新增 {@code TaskDecorator}</b>：提交时 {@link RuntimeContextSnapshot#capture()}、任务里 {@code
 * wrapRunnable} 显式安装，这样并发闸门看到的作用域与实际执行的作用域必然是同一份。
 *
 * <p>信号量按项目维度<b>惰性建表</b>（项目数是运行期才知道的），并在<b>运行结束时</b>释放——不是提交时就释放， 否则上限形同虚设。释放委托给后台任务自己的 {@code
 * finally}：任务异常过早退出释放太多了也不会漏（{@link #release} 用 原子标记防重复释放）。
 */
public final class AsyncRunService {

  private static final Logger LOG = LoggerFactory.getLogger(AsyncRunService.class);

  /** 建议重试间隔（秒）：契约未给公式，取「一轮心跳 + 一点余量」。 */
  private static final int RETRY_AFTER_SECONDS = 15;

  private final AgentService agentService;
  private final RunCoordinator coordinator;
  private final RunStore runStore;
  private final RunBudgetPolicy budgetPolicy;
  private final Executor executor;
  private final Clock clock;
  private final Semaphore globalPermits;
  private final ConcurrentMap<String, Semaphore> projectPermits = new ConcurrentHashMap<>();

  /**
   * @param agentService 真正跑 Agent 的入口
   * @param coordinator 运行协调器
   * @param runStore 运行存储（幂等查询）
   * @param budgetPolicy 分级预算与并发上限
   * @param executor 有界虚拟线程执行器
   * @param clock 时钟
   */
  public AsyncRunService(
      AgentService agentService,
      RunCoordinator coordinator,
      RunStore runStore,
      RunBudgetPolicy budgetPolicy,
      Executor executor,
      Clock clock) {
    this.agentService = Objects.requireNonNull(agentService, "agentService 不能为空");
    this.coordinator = Objects.requireNonNull(coordinator, "coordinator 不能为空");
    this.runStore = Objects.requireNonNull(runStore, "runStore 不能为空");
    this.budgetPolicy = Objects.requireNonNull(budgetPolicy, "budgetPolicy 不能为空");
    this.executor = Objects.requireNonNull(executor, "executor 不能为空");
    this.clock = clock == null ? Clock.systemUTC() : clock;
    this.globalPermits = new Semaphore(budgetPolicy.maxConcurrentAsyncGlobal(), true);
  }

  /**
   * 受理一次异步运行。
   *
   * @param session 已打开（并已通过会话授权）的会话
   * @param request 受理参数
   * @param entryPoint 入口名（审计 / 事件里可辨识，固定由服务端给）
   * @param toolGrant 本次运行的工具授权；{@code null} 沿用既有回落
   * @return 受理结果（新受理 {@code replayed=false}，幂等重放 {@code true}）
   * @throws IllegalArgumentException 预算越界
   * @throws AsyncRunThrottledException 并发槽位已满
   * @throws ArtifactConflictException 同键不同摘要（映射 409）
   */
  public AsyncRunSubmitResult submit(
      com.qualityos.core.session.Session session,
      AsyncRunRequest request,
      String entryPoint,
      ToolGrant toolGrant) {
    Objects.requireNonNull(session, "session 不能为空");
    Objects.requireNonNull(request, "request 不能为空");
    // 主体随运行一起传递：异步任务线程没有入站请求，PrincipalContext 必须在这里显式抓取（禁 InheritableThreadLocal）。
    // ① 预算封顶（越界 400，零写库）
    budgetPolicy.requireWithinCaps(request.timeoutSeconds(), request.maxIterations());
    ProjectContext scope = ProjectContextHolder.current();
    // ② 幂等判定先于任何并发闸门
    Optional<RunRecord> existing =
        runStore.findByIdempotencyKey(scope.projectId(), scope.env(), request.idempotencyKey());
    if (existing.isPresent()) {
      RunRecord record = existing.get();
      if (!equalsHash(record.requestHash(), request.requestHash())) {
        throw new ArtifactConflictException("同一 Idempotency-Key 不能改选请求内容");
      }
      return new AsyncRunSubmitResult(
          record.runId(), record.status(), scope.projectId(), scope.env(), true);
    }
    // ③ 并发闸门（全局 + 项目）
    Permit permit = acquirePermits(scope.projectId());
    // ④ 受理并提交
    Instant acceptedAt = clock.instant();
    Duration timeout =
        request.timeoutSeconds() == null
            ? coordinator.defaultTimeout()
            : Duration.ofSeconds(request.timeoutSeconds().longValue());
    String runId;
    try {
      runId =
          coordinator.acceptAsync(
              new RunCoordinator.Request(
                  session.id(),
                  session.profileName(),
                  entryPoint,
                  RunMode.NORMAL,
                  ownerPrincipalId(),
                  com.qualityos.core.trace.TraceContext.traceId(),
                  timeout,
                  null),
              new RunCoordinator.AsyncSpec(
                  request.idempotencyKey(),
                  request.requestHash(),
                  request.hasCallback() ? request.callbackUrl() : null,
                  request.externalRef(),
                  request.maxIterations(),
                  request.outputSchema(),
                  request.callbackHeaders()),
              toolGrant);
    } catch (RuntimeException failed) {
      permit.release();
      // 并发同键：两次请求几乎同时越过②的「没有已有记录」，随后都去插入；唯一索引只让一条成功。
      // 输掉的那条必须回到幂等语义（同摘要 → 200 重放，不同摘要 → 409），而不是把数据库约束冲突当 500 抛出去。
      if (isConstraintViolation(failed)) {
        RunRecord raced =
            runStore
                .findByIdempotencyKey(scope.projectId(), scope.env(), request.idempotencyKey())
                .orElse(null);
        if (raced != null) {
          if (!equalsHash(raced.requestHash(), request.requestHash())) {
            throw new ArtifactConflictException("同一 Idempotency-Key 不能改选请求内容");
          }
          return new AsyncRunSubmitResult(
              raced.runId(), raced.status(), scope.projectId(), scope.env(), true);
        }
      }
      throw failed;
    }
    dispatchAccepted(session, request, runId, permit, acceptedAt);
    return new AsyncRunSubmitResult(
        runId, RunStatus.ACCEPTED, scope.projectId(), scope.env(), false);
  }

  /**
   * 受理之后的两步：发布「已接受」并提交执行器。
   *
   * <p><b>两步都不能逃出异常口径</b>：只把 {@code acceptAsync} 包进 try 是不够的——{@code publishAccepted} 会写 {@code
   * runs.last_seq}，SQLite 写锁竞争下它同样会抛。那种情况下运行行已经受理并登记进活跃表，却永远没有 worker 去跑：槽位被永久 吃掉一格（积累到上限后所有异步受理都
   * 429，只能重启进程），运行则挂在 ACCEPTED 直到截止时间被误判成 TIMED_OUT。
   *
   * @param session 会话
   * @param request 受理参数
   * @param runId 已受理的运行号
   * @param permit 需要归还的并发槽位
   * @param acceptedAt 受理时刻
   */
  private void dispatchAccepted(
      com.qualityos.core.session.Session session,
      AsyncRunRequest request,
      String runId,
      Permit permit,
      Instant acceptedAt) {
    try {
      coordinator.publishAccepted(runId);
      launch(session, request, runId, permit, acceptedAt);
    } catch (RuntimeException failed) {
      permit.release();
      // 受理已赢下（运行行确实存在），失败只发生在派发前：必须收敛成失败，否则它永远没人跑。
      // fail 自身失败也不能盖住原始异常——原始失败才是运维需要看到的那个原因。
      try {
        coordinator.fail(runId, failed);
      } catch (RuntimeException convergeFailure) {
        LOG.warn(
            "受理后派发失败且终态收敛也失败（运行可能停在 ACCEPTED 等看门狗）：runId={} error={}",
            safe(runId),
            safe(convergeFailure.getMessage()));
      }
      throw failed;
    }
  }

  /**
   * 把「跑 Agent」提交给执行器。
   *
   * <p>{@code RunContext} 必须在<b>提交线程</b>里安装一次再提交：{@code RuntimeContextSnapshot.capture()} 抓的是当前 线程的
   * ThreadLocal，抓早一步就会拿到上一条请求的上下文。
   */
  private void launch(
      com.qualityos.core.session.Session session,
      AsyncRunRequest request,
      String runId,
      Permit permit,
      Instant acceptedAt) {
    RunContext context = coordinator.context(runId);
    Runnable task =
        () -> {
          try {
            boolean completed = false;
            try {
              agentService.process(session, request.message());
              completed = true;
            } catch (RuntimeException failure) {
              // 失败终态由 AgentService 的兜底写；这里只记日志，不再改写终态。
              LOG.warn(
                  "异步运行失败（终态由协调器写）：runId={} error={}", safe(runId), safe(failure.getMessage()));
            } catch (Error fatal) {
              // 虚拟线程里的 Error（OOM 等）也要保证槽位归还，否则并发上限会被永久吃掉一格。
              // 净化与 LOG 调用同形于本类既有的 safe() 助手（RunCoordinator 同样形态，findsecbugs 认可）；
              // 堆栈单独一条常量消息输出，避免与净化后的实参混在同一次调用里被判「无法确认」。
              LOG.error(
                  "异步运行遇到致命错误（槽位照常归还）：runId={} type={}",
                  safe(runId),
                  safe(fatal.getClass().getName()));
              LOG.error("异步运行致命错误堆栈", fatal);
              throw fatal;
            } finally {
              if (!completed) {
                // AgentService 的兜底只处理 RuntimeException；异常过早退出时补一次终态收敛，避免停在 ACCEPTED。
                coordinator.convergeFromToken(runId);
              }
            }
          } finally {
            permit.release();
          }
        };
    RuntimeContextSnapshot snapshot;
    try (RunContext.Scope ignored = RunContext.open(context)) {
      if (request.outputSchema() != null) {
        context.outputSchema(request.outputSchema());
      }
      if (request.maxIterations() != null) {
        context.maxIterationsOverride(request.maxIterations());
      }
      snapshot = RuntimeContextSnapshot.capture();
    }
    try {
      executor.execute(snapshot.wrapRunnable(task));
    } catch (RejectedExecutionException rejected) {
      permit.release();
      // 执行器拒绝（停机 / 饱和）：运行已落 ACCEPTED，必须收敛成失败，否则它会挂到截止时间被误判成 TIMED_OUT。
      coordinator.fail(runId, rejected);
      throw new AsyncRunThrottledException("异步执行器暂不可用，请稍后重试", RETRY_AFTER_SECONDS, "executor");
    }
    LOG.info(
        "异步运行已受理：runId={} sessionId={} timeoutSeconds={} maxIterations={}",
        safe(runId),
        safe(session.id()),
        Integer.toString((int) Duration.between(acceptedAt, context.deadlineAt()).getSeconds()),
        request.maxIterations() == null ? "profile-default" : request.maxIterations().toString());
  }

  /**
   * 取并发槽位：先全局、再项目。
   *
   * <p>顺序固定（全局 → 项目）以避免两把锁反向获取造成死锁；任一步失败都把已拿到的还回去。
   */
  private Permit acquirePermits(String projectId) {
    if (!globalPermits.tryAcquire()) {
      throw new AsyncRunThrottledException("全局异步并发已满，请稍后重试", RETRY_AFTER_SECONDS, "global");
    }
    Semaphore project =
        projectPermits.computeIfAbsent(
            projectId, ignored -> new Semaphore(budgetPolicy.maxConcurrentAsyncPerProject(), true));
    if (!project.tryAcquire()) {
      globalPermits.release();
      throw new AsyncRunThrottledException("项目异步并发已满，请稍后重试", RETRY_AFTER_SECONDS, "project");
    }
    return new Permit(project);
  }

  /** 当前可用并发（诊断 / 测试用）。 */
  public int availableGlobalPermits() {
    return globalPermits.availablePermits();
  }

  /** 某项目的可用并发（诊断 / 测试用）。 */
  public int availableProjectPermits(String projectId) {
    Semaphore project = projectPermits.get(projectId);
    return project == null
        ? budgetPolicy.maxConcurrentAsyncPerProject()
        : project.availablePermits();
  }

  /** 入站主体：未认证（本地模式）时为 null，运行不归属任何人（与同步入口同口径）。 */
  private static String ownerPrincipalId() {
    com.qualityos.core.security.Principal principal =
        com.qualityos.core.security.PrincipalContext.currentOrNull();
    return principal != null && principal.isAuthenticated() ? principal.id() : null;
  }

  /**
   * 唯一约束冲突判定（沿 cause 链）。
   *
   * <p>写在 core 而不是复用 storage 的助手：core 不得反向依赖 storage，也不认识 Hibernate（ArchUnit 红线）。 判据只有「{@code
   * SQLException} 的约束子类」与「标准消息关键字」两种，与 storage 的助手口径一致：SQLite 档把冲突包成 {@code GenericJDBCException} →
   * {@code SQLiteException}（不是约束子类），因此关键字兜底是必需的，不是冗余。
   */
  private static boolean isConstraintViolation(Throwable failure) {
    Throwable current = failure;
    while (current != null) {
      if (current instanceof java.sql.SQLIntegrityConstraintViolationException) {
        return true;
      }
      if (carriesConstraintKeyword(current.getMessage())) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  /** 消息里是否带标准约束关键字（拆成独立方法，避免 P3C 的「复杂条件」违规）。 */
  private static boolean carriesConstraintKeyword(String message) {
    if (message == null) {
      return false;
    }
    return message.contains("UNIQUE constraint")
        || message.contains("duplicate key")
        || message.contains("PRIMARY KEY");
  }

  private static boolean equalsHash(String left, String right) {
    return left == null ? right == null : left.equals(right);
  }

  /** CRLF 净化。 */
  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }

  /**
   * 一次受理持有的槽位；{@link #release()} 幂等。
   *
   * <p>同时持有全局与项目两把：全局槽位必须与整次运行同生命周期，否则「全局 16」只约束了「同时提交的请求数」， 而不是「同时跑着的运行数」——那和没有上限是一样的。
   */
  private final class Permit {

    private final Semaphore project;
    private final AtomicBoolean released = new AtomicBoolean();

    private Permit(Semaphore project) {
      this.project = project;
    }

    private void release() {
      if (released.compareAndSet(false, true)) {
        project.release();
        globalPermits.release();
      }
    }
  }
}

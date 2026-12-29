package com.qualityos.web.api;

import com.qualityos.core.agent.AgentService;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.session.Session;
import com.qualityos.core.trace.TraceContext;
import com.qualityos.web.error.AgentTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.core.task.AsyncTaskExecutor;

/**
 * 对外入口的 Agent 调用统一出口（26 节）：复用 {@link AgentService#process}，并施加 60 秒上限。
 *
 * <p><b>为什么另起一个任务</b>：ReAct 循环里的模型调用是阻塞 IO，没有统一可取消的超时点；只能在调用外层用 {@link Future#get(long, TimeUnit)}
 * 截断。执行器由 {@link ApiConfiguration} 显式创建（仅服务 Agent 调用），挂了全容器唯一的 {@code TraceTaskDecorator}，traceId /
 * MDC 能跨线程传播；每任务一个虚拟线程，不用 {@link java.util.concurrent.CompletableFuture}、不引入 Reactor（AGENTS H4⑤）。
 *
 * <p><b>超时后的语义</b>:请求线程立即释放并返回 504；底层调用可能忽略中断继续跑完（例如 HTTP 客户端尚未感知取消）。这是可接受的——
 * 会话与审计仍会由后台任务按正常路径落库，下一次请求看到的是完整历史，而不是半条。
 */
final class AgentCallExecutor {

  /** 课件与技术方案统一口径：Agent 调用最长 60 秒。 */
  static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

  private final AgentService agentService;
  private final AsyncTaskExecutor executor;
  private final Duration timeout;
  private final RunCoordinator runCoordinator;

  AgentCallExecutor(AgentService agentService, AsyncTaskExecutor executor) {
    this(agentService, executor, DEFAULT_TIMEOUT, null);
  }

  /** 测试可注入短超时，避免真等 60 秒。 */
  AgentCallExecutor(AgentService agentService, AsyncTaskExecutor executor, Duration timeout) {
    this(agentService, executor, timeout, null);
  }

  AgentCallExecutor(
      AgentService agentService,
      AsyncTaskExecutor executor,
      Duration timeout,
      RunCoordinator runCoordinator) {
    this.agentService = Objects.requireNonNull(agentService, "agentService 不能为空");
    this.executor = Objects.requireNonNull(executor, "executor 不能为空");
    this.timeout = Objects.requireNonNull(timeout, "timeout 不能为空");
    this.runCoordinator = runCoordinator;
  }

  /**
   * 在超时上限内跑完一次完整处理。
   *
   * @param session 会话（profileName 决定使用哪个 Agent）
   * @param userMessage 用户消息
   * @return Agent 最终答复
   * @throws AgentTimeoutException 超过上限
   */
  String process(Session session, String userMessage) {
    return process(session, userMessage, "web_sync", null, java.util.List.of()).reply();
  }

  String process(Session session, String userMessage, String entryPoint) {
    return process(session, userMessage, entryPoint, null, java.util.List.of()).reply();
  }

  /**
   * 068：在超时上限内跑完一次完整处理，并带回本次运行的结构化输出。
   *
   * <p>结构化输出必须在运行上下文的作用域内取走：运行收尾后协调器会把活跃上下文出表，之后再查只能拿到 null， 「已通过校验的 JSON」就会在同步响应里凭空消失。
   *
   * @param outputSchema 本次运行期望的结构化输出规格；{@code null} = 自由文本（既有行为）
   * @return 答复与（可能为空的）结构化输出
   */
  CallResult process(
      Session session,
      String userMessage,
      String entryPoint,
      com.qualityos.core.schema.OutputSchemaSpec outputSchema) {
    return process(session, userMessage, entryPoint, outputSchema, java.util.List.of());
  }

  /**
   * PRD-Q04：带图片的完整处理。
   *
   * @param images 本轮用户消息的图片块（空表 = 既有行为）
   */
  CallResult process(
      Session session,
      String userMessage,
      String entryPoint,
      com.qualityos.core.schema.OutputSchemaSpec outputSchema,
      java.util.List<com.qualityos.core.media.ContentPart> images) {
    if (runCoordinator != null) {
      var waiting = runCoordinator.waitingForSession(session.id());
      if (waiting.isPresent()) {
        RunCoordinator.WaitingRun run = waiting.get();
        throw new com.qualityos.core.interaction.SessionBusyException(
            session.id(), run.runId(), run.requestId());
      }
    }
    if (runCoordinator == null) {
      return new CallResult(
          await(executor.submit(() -> processAgent(session, userMessage, images))),
          null,
          java.util.List.of());
    }
    var principal = PrincipalContext.current();
    String owner = principal.isAuthenticated() ? principal.id() : null;
    String runId =
        runCoordinator.accept(
            new RunCoordinator.Request(
                session.id(),
                session.profileName(),
                entryPoint,
                RunMode.NORMAL,
                owner,
                TraceContext.traceId(),
                timeout,
                null));
    runCoordinator.publishAccepted(runId);
    try (RunContext.Scope ignored = RunContext.open(runCoordinator.context(runId))) {
      if (outputSchema != null) {
        RunContext.current().outputSchema(outputSchema);
      }
      Future<String> future = executor.submit(() -> processAgent(session, userMessage, images));
      try {
        String reply = await(future);
        return new CallResult(
            reply,
            RunContext.current().structuredOutput(),
            RunContext.current().structuredOutputErrors());
      } catch (AgentTimeoutException timeoutError) {
        runCoordinator.timeout(runId);
        throw timeoutError;
      }
    }
  }

  /**
   * 一次同步调用的结果。
   *
   * @param reply 最终答复
   * @param structuredOutput 已通过 Schema 校验的解析结果；自由文本运行为 null
   * @param structuredOutputErrors 结构化输出最终失败的字段路径清单；无此类失败时为空表
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "确认误报：JsonNode 由 RunContext.structuredOutput() 返回深拷贝，调用方拿到的是独立副本。")
  record CallResult(
      String reply,
      com.fasterxml.jackson.databind.JsonNode structuredOutput,
      java.util.List<String> structuredOutputErrors) {}

  /**
   * 068：同步运行的完整结果：终态、标识与结构化输出一起返回，供 {@code POST /api/v1/runs} 直接渲染。
   *
   * <p>与 {@link #process} 的区别只有一处：结构化输出失败<b>不抛异常</b>，而是折成 {@code FAILED /
   * STRUCTURED_OUTPUT_INVALID} 的结果对象——同步端点的契约是「用一个响应信封说明这次运行的结果」， 让客户端再解析一次 500 才能拿到字段路径，等于把契约拆成两套。
   *
   * @param status 终态（{@code COMPLETED} / {@code FAILED}）
   * @param terminalReason 终态原因
   * @param reply 最终答复（失败时为 null）
   * @param runId 运行标识
   * @param sessionId 会话标识
   * @param structuredOutput 已通过校验的解析结果（失败或未声明 Schema 时为 null）
   * @param errorDetail 结构化输出失败的字段路径清单（成功时为空表）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "确认误报：JsonNode 与 List 都由 RunContext 的访问器返回不可变副本。")
  record SyncResult(
      String status,
      String terminalReason,
      String reply,
      String runId,
      String sessionId,
      com.fasterxml.jackson.databind.JsonNode structuredOutput,
      java.util.List<String> errorDetail) {}

  /**
   * 068：跑一次同步运行并把结果与结构化输出一起带回。
   *
   * <p>未装配协调器时（轻量装配）没有运行标识可报，按 {@code COMPLETED} 且无结构化输出返回——与 26 节的降级口径一致。
   */
  SyncResult runSync(
      Session session,
      String userMessage,
      String entryPoint,
      com.qualityos.core.schema.OutputSchemaSpec outputSchema) {
    return runSync(session, userMessage, entryPoint, outputSchema, java.util.List.of());
  }

  /** PRD-Q04：带图片的同步运行。 */
  SyncResult runSync(
      Session session,
      String userMessage,
      String entryPoint,
      com.qualityos.core.schema.OutputSchemaSpec outputSchema,
      java.util.List<com.qualityos.core.media.ContentPart> images) {
    if (runCoordinator == null) {
      String reply =
          await(executor.submit(() -> agentService.process(session, userMessage, images)));
      return new SyncResult(
          "COMPLETED", null, reply, null, session.id(), null, java.util.List.of());
    }
    var waiting = runCoordinator.waitingForSession(session.id());
    if (waiting.isPresent()) {
      RunCoordinator.WaitingRun run = waiting.get();
      throw new com.qualityos.core.interaction.SessionBusyException(
          session.id(), run.runId(), run.requestId());
    }
    var principal = PrincipalContext.current();
    String owner = principal.isAuthenticated() ? principal.id() : null;
    String runId =
        runCoordinator.accept(
            new RunCoordinator.Request(
                session.id(),
                session.profileName(),
                entryPoint,
                RunMode.NORMAL,
                owner,
                TraceContext.traceId(),
                timeout,
                null));
    runCoordinator.publishAccepted(runId);
    try (RunContext.Scope ignored = RunContext.open(runCoordinator.context(runId))) {
      if (outputSchema != null) {
        RunContext.current().outputSchema(outputSchema);
      }
      Future<String> future = executor.submit(() -> processAgent(session, userMessage, images));
      try {
        String reply = await(future);
        return new SyncResult(
            "COMPLETED",
            null,
            reply,
            runId,
            session.id(),
            RunContext.current().structuredOutput(),
            java.util.List.of());
      } catch (com.qualityos.core.schema.StructuredOutputValidationException invalid) {
        return new SyncResult(
            "FAILED",
            com.qualityos.core.schema.StructuredOutputValidationException.ERROR_CODE,
            null,
            runId,
            session.id(),
            null,
            invalid.validationErrors());
      } catch (AgentTimeoutException timeoutError) {
        runCoordinator.timeout(runId);
        throw timeoutError;
      }
    }
  }

  /** PRD-Q04：无图时走与既有 2 参方法完全相同的路径（既有单测按 2 参方法打桩，行为也必须逐字节一致）。 */
  private String processAgent(
      Session session,
      String userMessage,
      java.util.List<com.qualityos.core.media.ContentPart> images) {
    return images == null || images.isEmpty()
        ? agentService.process(session, userMessage)
        : agentService.process(session, userMessage, images);
  }

  private String await(Future<String> future) {
    try {
      return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      future.cancel(true);
      throw new AgentTimeoutException("Agent 调用超过 60 秒");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Agent 调用被中断", e);
    } catch (ExecutionException e) {
      throw rethrow(e);
    }
  }

  private static RuntimeException rethrow(ExecutionException e) {
    Throwable cause = e.getCause();
    if (cause instanceof RuntimeException runtime) {
      return runtime;
    }
    if (cause instanceof Error error) {
      throw error;
    }
    return new IllegalStateException("Agent 调用失败", cause);
  }
}

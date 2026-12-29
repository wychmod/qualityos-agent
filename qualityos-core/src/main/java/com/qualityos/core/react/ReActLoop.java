package com.qualityos.core.react;

import com.qualityos.core.interaction.RunInteraction;
import com.qualityos.core.interaction.RunSuspendException;
import com.qualityos.core.interaction.SuspendedRunState;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.prompt.BudgetExceededException;
import com.qualityos.core.prompt.PromptBuildResult;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.provider.Usage;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunEventType;
import com.qualityos.core.run.RunStopReason;
import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.schema.StructuredOutputRepair;
import com.qualityos.core.schema.StructuredOutputValidationException;
import com.qualityos.core.schema.StructuredOutputValidationResult;
import com.qualityos.core.schema.StructuredOutputValidator;
import com.qualityos.core.session.Session;
import com.qualityos.core.tool.ParallelToolDispatcher;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolGrant;
import com.qualityos.core.tool.ToolResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 自实现的 ReAct 循环引擎（宪法原则 II）：反复「组装上下文 → 调 Provider → 判断有无工具调用」，有则逐个执行并回填，无则以该轮
 * 输出收尾；转满最大轮数强制收尾并返回固定终止文案。
 *
 * <p>迭代上限取 {@code profile.settings().maxIterations()}（默认 10）；工具调用的执行权唯一在 {@link
 * ToolExecutor}；上下文组装走 {@link PromptBuilder#buildWithBudget(Session,
 * Profile)}（019），由预算层负责大结果收缩与历史裁剪，本循环不做任何文本压缩。
 *
 * <p><b>021 并行调度</b>：单轮工具调用交给 {@link ParallelToolDispatcher}——连续只读批在有界虚拟线程上并发， 写 / 外发 /
 * 未知类别保持串行屏障，结果按模型原请求顺序回填。取消或截止时间到达时不再启动排队调用，本循环立即收尾。
 *
 * <p><b>预算不足</b>：{@link BudgetExceededException} 绝不在此吞掉——向上抛给 {@code AgentService} 与 018 {@code
 * RunCoordinator}，由后者落唯一 {@code FAILED} 终态并把可调整来源原样透出（FR-004）。抛出前本循环未调用过 Provider。
 *
 * <p>循环本身不开链路作用域、无 {@code synchronized}（阻塞调用不得进锁，AGENTS.md §5.2）；traceId 由 {@code AgentService}
 * 或更外层入口统一开。
 */
public final class ReActLoop {

  /** 转满最大轮数后的固定终止文案（FR-004；不拼接最后一条模型输出，research D-14）。 */
  static final String MAX_ITERATIONS_REPLY = "达到最大轮数，已停止";

  /** 只读工具连续重复失败达到阈值时提前收尾的固定终止文案（035 US3）。 */
  static final String REPEATED_FAILURE_REPLY = "同一只读工具连续重复失败，已提前停止";

  /** 068：声明了 Schema 却因只读工具连续重复失败提前收尾时的终态失败原因。 */
  private static final String REPEATED_FAILURE_SCHEMA_ERROR =
      "$: 因只读工具连续重复失败提前停止，未给出符合 JSON Schema 的最终输出";

  /** 022：可挂起的执行结果。 */
  public sealed interface ReActOutcome permits ReActOutcome.Finished, ReActOutcome.Suspended {

    /**
     * 正常收尾。
     *
     * @param reply 最终答复文本；撞满轮数时是 {@link ReActLoop#MAX_ITERATIONS_REPLY}，重复失败提前收尾时是 {@link
     *     ReActLoop#REPEATED_FAILURE_REPLY}
     * @param stopReason 结构化停止原因（035）：自然答完、撞满轮数或只读工具连续重复失败
     * @param detail 终态诊断明细（035 US3，仅 {@link RunStopReason#REPEATED_FAILURE} 非空）：触发停止的工具调用 ID 与
     *     脱敏后的失败摘要，由 {@code RunCoordinator} 写入 {@code errorMessage} 供终态回查
     */
    record Finished(String reply, RunStopReason stopReason, String detail) implements ReActOutcome {

      /** 035 之前的兼容构造：只带答复，停止原因按 {@link RunStopReason#NATURAL} 处理。 */
      public Finished(String reply) {
        this(reply, RunStopReason.NATURAL, null);
      }

      /** 035 US1 的兼容构造：只带答复与停止原因，无诊断明细。 */
      public Finished(String reply, RunStopReason stopReason) {
        this(reply, stopReason, null);
      }
    }

    @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
        value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
        justification = "确认误报：Suspended 只在同一次执行内传递挂起信号与快照，不跨线程共享也不对外暴露。")
    record Suspended(SuspendedRunState state, RunSuspendException signal) implements ReActOutcome {}
  }

  private static final Logger LOG = LoggerFactory.getLogger(ReActLoop.class);

  private final ProviderService providerService;
  private final PromptBuilder promptBuilder;
  private final ToolExecutor toolExecutor;
  private final ParallelToolDispatcher dispatcher;
  private final com.qualityos.core.recovery.ProviderRecoveryCoordinator recoveryCoordinator;

  /** 035 US3：失败摘要脱敏器（无已配置密钥的实例也不为 null）。 */
  private final com.qualityos.core.security.SensitiveDataSanitizer sanitizer;

  /** 021 前的装配：无并行调度器时单轮工具顺序执行（既有行为）。 */
  public ReActLoop(
      ProviderService providerService, PromptBuilder promptBuilder, ToolExecutor toolExecutor) {
    this(providerService, promptBuilder, toolExecutor, null);
  }

  /**
   * 021 完整装配：带并行调度器。dispatcher 为 null 时退回逐项顺序执行，供未启用并发的轻量上下文使用。
   *
   * @param providerService 模型调用
   * @param promptBuilder 上下文组装
   * @param toolExecutor 工具执行唯一出口
   * @param dispatcher 单轮工具并行调度器（可空）
   */
  public ReActLoop(
      ProviderService providerService,
      PromptBuilder promptBuilder,
      ToolExecutor toolExecutor,
      ParallelToolDispatcher dispatcher) {
    this(providerService, promptBuilder, toolExecutor, dispatcher, null);
  }

  /**
   * 032 完整装配：模型步骤经步骤级故障恢复协调器执行；协调器为 null 时保持 032 前的单次调用行为。
   *
   * @param providerService 模型调用
   * @param promptBuilder 上下文组装
   * @param toolExecutor 工具执行唯一出口
   * @param dispatcher 单轮工具并行调度器（可空）
   * @param recoveryCoordinator 步骤级恢复协调器（可空）
   */
  public ReActLoop(
      ProviderService providerService,
      PromptBuilder promptBuilder,
      ToolExecutor toolExecutor,
      ParallelToolDispatcher dispatcher,
      com.qualityos.core.recovery.ProviderRecoveryCoordinator recoveryCoordinator) {
    this(providerService, promptBuilder, toolExecutor, dispatcher, recoveryCoordinator, null);
  }

  /**
   * 035 US3 完整装配：在 032 之上补重复失败摘要所需的脱敏器。
   *
   * <p>只读性由 {@link ToolExecutor#isReadOnlyTool(String)} 判定（目录只在该类持有，避免出现第二个判定来源），故本类不需要 工具目录。脱敏器为
   * null 时退回「无已配置密钥」的实例，既有装配与单测行为完全不变；是否真正生效仍取决于 {@code profile.repeatedFailure().enabled()}（FR-013
   * 默认关闭）。
   *
   * @param providerService 模型调用
   * @param promptBuilder 上下文组装
   * @param toolExecutor 工具执行唯一出口（同时提供只读性判定）
   * @param dispatcher 单轮工具并行调度器（可空）
   * @param recoveryCoordinator 步骤级恢复协调器（可空）
   * @param sanitizer 失败摘要脱敏器（可空则用无已配置密钥的实例）
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：六个参数都是注入的只读协作者（ProviderService / PromptBuilder / ToolExecutor / "
              + "ParallelToolDispatcher / ProviderRecoveryCoordinator / SensitiveDataSanitizer），"
              + "本类不返回它们，也不暴露其内部集合。SpotBugs 只因 PromptBuilder 在 068 新增了一个注入字段"
              + "（ModelCapabilityRegistry）就把它整体判为可变类型。撤销条件：本类新增暴露上述字段的 getter 或 public 字段。")
  public ReActLoop(
      ProviderService providerService,
      PromptBuilder promptBuilder,
      ToolExecutor toolExecutor,
      ParallelToolDispatcher dispatcher,
      com.qualityos.core.recovery.ProviderRecoveryCoordinator recoveryCoordinator,
      com.qualityos.core.security.SensitiveDataSanitizer sanitizer) {
    this.providerService = providerService;
    this.promptBuilder = promptBuilder;
    this.toolExecutor = toolExecutor;
    this.dispatcher = dispatcher;
    this.recoveryCoordinator = recoveryCoordinator;
    this.sanitizer =
        sanitizer == null
            ? new com.qualityos.core.security.SensitiveDataSanitizer(java.util.List.of())
            : sanitizer;
  }

  /**
   * 跑一轮完整的处理。
   *
   * @param session 本次会话（每轮响应与工具结果就地累积进它）
   * @param userMessage 本条用户消息（进入循环前先 append 进会话）
   * @param profile 本次处理的 Agent 运行配置（提供迭代上限）
   * @return 最终答复文本，或转满上限的固定终止文案
   * @throws BudgetExceededException 必需输入加预留输出超过模型窗口（Provider 调用数为 0）
   */
  public String run(Session session, String userMessage, Profile profile) {
    return runWithReason(session, userMessage, profile).reply();
  }

  /**
   * 035：与 {@link #run} 同一循环，但同时返回结构化停止原因。
   *
   * <p>结束判定只看轮内响应：某轮没有工具请求即自然收尾——包括恰好用尽 {@code maxIterations} 的那一轮；只有该轮仍在请求工具、 循环无法再进一轮时才判 {@link
   * RunStopReason#MAX_ITERATIONS}。
   *
   * @param session 本次会话（每轮响应与工具结果就地累积进它）
   * @param userMessage 本条用户消息
   * @param profile 运行配置（提供迭代上限）
   * @return 答复文本与停止原因
   * @throws BudgetExceededException 必需输入加预留输出超过模型窗口（Provider 调用数为 0）
   */
  public ReActOutcome.Finished runWithReason(Session session, String userMessage, Profile profile) {
    return runWithReason0(session, userMessage, profile, List.of());
  }

  /**
   * PRD-Q04：与 {@link #runWithReason} 同一循环，但本轮用户消息可携带图片块。
   *
   * <p>图片只以 {@link com.qualityos.core.media.ImagePart} 元数据进入 {@code parts}；{@code images}
   * 为空时与既有方法逐字节一致。
   *
   * @param images 本轮用户消息的图片块（空表 = 纯文本）
   */
  public ReActOutcome.Finished runWithReason(
      Session session,
      String userMessage,
      Profile profile,
      List<com.qualityos.core.media.ContentPart> images) {
    // 无图时必须走与既有 3 参方法完全相同的路径：既有单测按 3 参方法打桩。
    if (images == null || images.isEmpty()) {
      return runWithReason(session, userMessage, profile);
    }
    return runWithReason0(session, userMessage, profile, images);
  }

  /** 带图 / 无图共用的循环主体（无图时 {@code images} 为空表）。 */
  private ReActOutcome.Finished runWithReason0(
      Session session,
      String userMessage,
      Profile profile,
      List<com.qualityos.core.media.ContentPart> images) {
    session.appendUserMessage(userMessage, images);
    // PRD-Q05：本次运行若显式申请了轮数上限（异步长任务），以它为准则；无覆盖值时逐项等于既有行为。
    int maxIterations = RunContext.currentMaxIterations(profile.settings().maxIterations());
    RepeatedFailureState repeatedFailures = newState(profile);
    StructuredOutputRepair pendingRepair = null;
    int repairsUsed = 0;
    for (int i = 0; i < maxIterations; i++) {
      checkpoint();
      int turn = i + 1;
      ModelStep step = modelStep(turn, session, profile, pendingRepair != null);
      // 068：本轮的纠偏反馈已消费，非纠偏轮不得再被标成纠偏轮（a90273b9 的同一口径）。
      pendingRepair = null;
      clearPendingRepair();
      PromptBuildResult built = step.build();
      ProviderResponse response = step.response();
      recordUsage(profile, built, response);
      if (response.toolCalls().isEmpty()) {
        String reply = textOf(response.content());
        OutputDecision decision = inspectFinalOutput(profile, reply, repairsUsed, turn);
        if (decision.accepted()) {
          // 068：校验通过才把缓冲的正文放出去，再落盘「通过校验的最终答复」；非法草稿从不进 sessions.messages_json。
          return finishWithReply(session, profile, step, response, reply, turn);
        }
        // 068：非法草稿整段丢弃——既不对外发，也不进会话历史。
        RepairTurn repairTurn =
            planRepair(profile, step, decision, turn, maxIterations, repairsUsed);
        repairsUsed = repairTurn.repairsUsed();
        pendingRepair = repairTurn.repair();
        continue;
      }
      // 本轮是工具轮：正文只是过程旁白，不是交付物，照既有行为原样发出。
      flushDeltas(step.buffer(), turn);
      session.appendAssistantMessage(response);
      LOG.info(
          "ReAct 轮次：profile={} 第 {} 轮请求 {} 个工具",
          safe(profile.name()),
          turn,
          response.toolCalls().size());
      RunContext turnContext = RunContext.current();
      if (turnContext != null) {
        turnContext.turn(turn);
      }
      List<ToolCallRequest> identified = identifyAll(response.toolCalls(), turn);
      ToolRound round = executeTools(session, profile, identified, repeatedFailures);
      if (round.halted()) {
        // 021：取消 / 截止时间到达后不再发起下一轮模型调用，终态由 018 RunCoordinator 按令牌收敛（035 FR-003 不改该口径）。
        LOG.info("ReAct 因取消或截止提前收尾：profile={} 第 {} 轮", safe(profile.name()), turn);
        return new ReActOutcome.Finished("");
      }
      if (round.repeatedFailureStop() != null) {
        // 035 US3：同一个只读工具、等价参数、同一种失败连续达到阈值——不再发起下一轮模型，直接给出可识别的停止原因。
        // 068：声明了 Schema 的运行不能以「重复失败」冒充完成。
        failIfSchemaUnsatisfied(profile, REPEATED_FAILURE_SCHEMA_ERROR);
        return repeatedFailureStop(profile, turn, round.repeatedFailureStop());
      }
    }
    LOG.warn("ReAct 转满最大轮数强制收尾：profile={} 上限={}", safe(profile.name()), maxIterations);
    // 068：整段运行都没交出合规 JSON（一直调工具直到轮数用尽），同样按结构化输出失败收尾，绝不返回「已完成」假象。
    failIfSchemaUnsatisfied(profile);
    return new ReActOutcome.Finished(MAX_ITERATIONS_REPLY, RunStopReason.MAX_ITERATIONS);
  }

  /** 035 US3：按 Profile 开关构造本次运行独有的计数状态；关闭时不构造（记录为 null）。 */
  private RepeatedFailureState newState(Profile profile) {
    Profile.RepeatedFailureConfig config = profile.repeatedFailure();
    if (config == null || !config.enabled()) {
      return null;
    }
    return new RepeatedFailureState(sanitizer);
  }

  /** 035 US3：达到阈值 → 固定文案 + 可辨识原因 + 工具调用 ID 与脱敏失败摘要。 */
  private static ReActOutcome.Finished repeatedFailureStop(
      Profile profile, int turn, RepeatedFailureState.StopDecision decision) {
    LOG.warn(
        "ReAct 因只读工具连续重复失败提前收尾：profile={} 第 {} 轮 tool={} consecutive={}",
        safe(profile.name()),
        turn,
        safe(decision.toolName()),
        decision.consecutiveCount());
    return new ReActOutcome.Finished(
        REPEATED_FAILURE_REPLY, RunStopReason.REPEATED_FAILURE, decision.detail());
  }

  /**
   * 022：交互运行的可挂起执行。遇到 ask_user 或需审批动作时返回 {@link ReActOutcome.Suspended}，由上层持久化后释放线程与锁。
   *
   * @param session 会话（用户消息先入历史）
   * @param userMessage 本条用户消息
   * @param profile 运行配置
   * @return 正常收尾或挂起
   */
  public ReActOutcome runInterruptible(Session session, String userMessage, Profile profile) {
    session.appendUserMessage(userMessage);
    return runIterations(session, profile, 1, List.of(), 0, List.of(), false, newState(profile));
  }

  /** PRD-Q04：交互运行入口的可带图重载（{@code images} 为空时与既有行为一致）。 */
  public ReActOutcome runInterruptible(
      Session session,
      String userMessage,
      Profile profile,
      List<com.qualityos.core.media.ContentPart> images) {
    if (images == null || images.isEmpty()) {
      return runInterruptible(session, userMessage, profile);
    }
    session.appendUserMessage(userMessage, images);
    return runIterations(session, profile, 1, List.of(), 0, List.of(), false, newState(profile));
  }

  /**
   * 022：从挂起快照恢复。先应用人类决定，再继续本轮剩余工具与后续迭代；目标漂移可再次挂起。
   *
   * @param session 重新加载后的会话（历史版本须与快照一致）
   * @param profile 运行配置
   * @param state 挂起快照
   * @param interaction 已决定的人机交互
   * @return 正常收尾或再次挂起
   */
  public ReActOutcome resume(
      Session session, Profile profile, SuspendedRunState state, RunInteraction interaction) {
    List<ToolCallRequest> calls = state.pendingToolCalls();
    int index = state.currentToolCallIndex();
    List<SuspendedRunState.CompletedToolCallResult> completed =
        new ArrayList<>(state.completedToolResults());
    if (index < calls.size()) {
      ToolCallRequest call = calls.get(index);
      ToolResult result;
      try {
        result = toolExecutor.applyInteraction(session.id(), call, interaction);
      } catch (RunSuspendException signal) {
        return new ReActLoop.ReActOutcome.Suspended(
            snapshotState(
                session,
                calls,
                index,
                completed,
                signal,
                state.iterationIndex(),
                state.maxIterations(),
                state.activeBudgetMs()),
            signal);
      }
      session.appendToolResult(call.id(), call.name(), result);
      completed.add(new SuspendedRunState.CompletedToolCallResult(call.id(), call.name(), result));
      index++;
    }
    return runIterations(
        session, profile, state.iterationIndex(), calls, index, completed, true, newState(profile));
  }

  /**
   * 057：从已经在历史里的对话续跑（断点恢复）。
   *
   * <p><b>不 append 用户消息</b>：恢复面对的历史已经包含原任务 USER、全部 ASSISTANT 工具请求与其 TOOL 结果（存储侧 + 快照尾部副本 合并而来）。再
   * append 一次会让模型看到两条相同的任务，可能把已经完成的步骤重做一遍。
   *
   * <p>进入点与 {@link #runInterruptible} 相同（第 1 轮、无待执行调用），因此后续行为与一次正常运行逐项一致：同样受轮数上限、取消令牌、 预算与 021
   * 并行调度约束。
   *
   * @param session 已合并历史尾部的会话
   * @param profile 运行配置
   * @return 正常收尾（恢复路径不产生挂起：没有待应用的人工决定）
   */
  public ReActOutcome.Finished resumeFromHistory(Session session, Profile profile) {
    ReActOutcome outcome =
        runIterations(session, profile, 1, List.of(), 0, List.of(), false, newState(profile));
    if (outcome instanceof ReActOutcome.Finished finished) {
      return finished;
    }
    // 交互式挂起不应出现在恢复路径（这里不带 interaction）；出现时按「无进一步动作」收尾，绝不吞掉状态。
    LOG.warn("恢复路径出现挂起结果，按空答复收尾：profile={}", safe(profile.name()));
    return new ReActOutcome.Finished("");
  }

  /**
   * 022 的可挂起迭代循环主体。
   *
   * @param repeatedFailures 035 US3 的本次运行计数状态；null 表示未启用。每次进入（含 {@code resume} 触发的续跑）都由
   *     调用方新建：{@code ReActLoop} 是容器共享的单例，状态若挂在实例字段上，两个并发运行会互相覆盖计数（FR-012）。偏差说明：
   *     挂起不持久化该状态，恢复后的续跑从零计数——宁可少停一次，也不凭空多停一次。
   */
  private ReActOutcome runIterations(
      Session session,
      Profile profile,
      int startIteration,
      List<ToolCallRequest> pendingCalls,
      int pendingIndex,
      List<SuspendedRunState.CompletedToolCallResult> completed,
      boolean hasPendingTurn,
      RepeatedFailureState repeatedFailures) {
    // PRD-Q05：与 runWithReason 同口径——显式申请的轮数上限覆盖 Profile 默认。
    int maxIterations = RunContext.currentMaxIterations(profile.settings().maxIterations());
    int iteration = Math.max(1, startIteration);
    List<ToolCallRequest> calls = pendingCalls;
    int index = pendingIndex;
    List<SuspendedRunState.CompletedToolCallResult> done = new ArrayList<>(completed);
    boolean pending = hasPendingTurn;
    int threshold = repeatedFailures == null ? 0 : profile.repeatedFailure().threshold();
    com.qualityos.core.schema.StructuredOutputRepair pendingRepair = null;
    int repairsUsed = 0;
    while (iteration <= maxIterations) {
      checkpoint();
      if (!pending) {
        IterationStep step =
            advanceIteration(
                session, profile, iteration, pendingRepair, repairsUsed, maxIterations);
        // 068：本轮的纠偏反馈已经消费；若本轮返回工具调用，下一轮不能再被误标为纠偏轮。
        pendingRepair = null;
        if (step.finished() != null) {
          return step.finished();
        }
        if (step.repairTurn() != null) {
          repairsUsed = step.repairTurn().repairsUsed();
          pendingRepair = step.repairTurn().repair();
          // 068：不写会话、不重跑工具，直接进入下一次模型调用。
          iteration++;
          continue;
        }
        calls = step.calls();
        index = 0;
        done = new ArrayList<>();
        pending = true;
      }
      while (index < calls.size()) {
        checkpoint();
        ToolCallRequest call = calls.get(index);
        try {
          ToolResult result = toolExecutor.executeInteractive(session.id(), call);
          session.appendToolResult(call.id(), call.name(), result);
          done.add(new SuspendedRunState.CompletedToolCallResult(call.id(), call.name(), result));
          index++;
        } catch (RunSuspendException signal) {
          SuspendedRunState state =
              snapshotState(session, calls, index, done, signal, iteration, maxIterations, 60_000L);
          return new ReActLoop.ReActOutcome.Suspended(state, signal);
        }
      }
      // 035 US3：交互运行同样在整轮回填后判定（理由见 executeTools：不得拆散工具配对组）。
      // 参数原文只能从本轮的 calls 取——done 里只留 ID 与结果，用它替代会让参数指纹失真。
      RepeatedFailureState.StopDecision stop =
          observeRound(repeatedFailures, pairWithCalls(calls, done), threshold);
      if (stop != null) {
        failIfSchemaUnsatisfied(profile, REPEATED_FAILURE_SCHEMA_ERROR);
        return repeatedFailureStop(profile, iteration, stop);
      }
      pending = false;
      calls = List.of();
      index = 0;
      done = new ArrayList<>();
      iteration++;
    }
    LOG.warn("ReAct 转满最大轮数强制收尾：profile={} 上限={}", safe(profile.name()), maxIterations);
    // 068：与 runWithReason 同口径——指定了 Schema 却始终没交出合规 JSON，绝不返回「已完成」假象。
    failIfSchemaUnsatisfied(profile);
    return new ReActLoop.ReActOutcome.Finished(MAX_ITERATIONS_REPLY, RunStopReason.MAX_ITERATIONS);
  }

  /**
   * 022 循环的一次「无待执行工具」推进：跑一次模型步骤，并把它归一成三种结果之一。
   *
   * <p>抽出来是为了让 {@link #runIterations} 保持可读（P3C 单方法 80 行上限）——挂起恢复、工具重放与结构化输出纠偏
   * 三套状态机混在一个循环体里，任何一处新增分支都会让「哪条路径落盘、哪条路径重跑工具」难以复核。
   *
   * @return 收尾结果、纠偏安排，或本轮待执行工具
   */
  private IterationStep advanceIteration(
      Session session,
      Profile profile,
      int iteration,
      StructuredOutputRepair pendingRepair,
      int repairsUsed,
      int maxIterations) {
    ModelStep step = modelStep(iteration, session, profile, pendingRepair != null);
    clearPendingRepair();
    recordUsage(profile, step.build(), step.response());
    ProviderResponse response = step.response();
    if (!response.toolCalls().isEmpty()) {
      // 本轮是工具轮：正文只是过程旁白，不是交付物，照既有行为原样发出。
      flushDeltas(step.buffer(), iteration);
      session.appendAssistantMessage(response);
      RunContext turnContext = RunContext.current();
      if (turnContext != null) {
        turnContext.turn(iteration);
      }
      return IterationStep.tools(identifyAll(response.toolCalls(), iteration));
    }
    String reply = textOf(response.content());
    OutputDecision decision = inspectFinalOutput(profile, reply, repairsUsed, iteration);
    if (decision.accepted()) {
      return IterationStep.finished(
          finishWithReply(session, profile, step, response, reply, iteration));
    }
    return IterationStep.repair(
        planRepair(profile, step, decision, iteration, maxIterations, repairsUsed));
  }

  /**
   * 一次迭代推进的结果（三者互斥）。
   *
   * @param finished 已自然收尾时的终态；否则 null
   * @param repairTurn 需要再跑一次纠偏轮时的安排；否则 null
   * @param calls 本轮待执行的工具调用；前两者为 null 时使用
   */
  private record IterationStep(
      ReActOutcome.Finished finished, RepairTurn repairTurn, List<ToolCallRequest> calls) {

    private static IterationStep finished(ReActOutcome.Finished outcome) {
      return new IterationStep(outcome, null, List.of());
    }

    private static IterationStep repair(RepairTurn repairTurn) {
      return new IterationStep(null, repairTurn, List.of());
    }

    private static IterationStep tools(List<ToolCallRequest> calls) {
      return new IterationStep(null, null, calls);
    }
  }

  /** 068：无工具调用的合规答复——原先的增量放行、落盘与收尾（两处循环共用同一口径）。 */
  private ReActOutcome.Finished finishWithReply(
      Session session,
      Profile profile,
      ModelStep step,
      ProviderResponse response,
      String reply,
      int iteration) {
    LOG.info("ReAct 收尾：profile={} 第 {} 轮无工具调用", safe(profile.name()), iteration);
    // 035：最后一轮恰好无工具请求也算自然收尾——本分支先于迭代递增与上限判定，故不会误判成 MAX_ITERATIONS。
    flushDeltas(step.buffer(), iteration);
    session.appendAssistantMessage(response);
    return new ReActOutcome.Finished(reply, RunStopReason.NATURAL);
  }

  /**
   * 068：为一次未通过的最终答复安排纠偏轮。
   *
   * <p>三件事必须同进同退：非法草稿整段丢弃（不对外发、不入历史）、纠偏计数 +1、反馈挂到上下文等下一轮注入。轮数用尽时在这里 直接抛 {@link
   * StructuredOutputValidationException}，绝不让调用方多跑一次「碰运气」的模型调用。
   *
   * @return 下一次纠偏的反馈与累计次数
   */
  private RepairTurn planRepair(
      Profile profile,
      ModelStep step,
      OutputDecision decision,
      int iteration,
      int maxIterations,
      int repairsUsed) {
    if (iteration >= maxIterations) {
      throw maxIterationsOverflow(profile, decision);
    }
    if (step.buffer() != null) {
      step.buffer().take();
    }
    int used = repairsUsed + 1;
    LOG.info(
        "ReAct 结构化输出纠偏：profile={} 第 {} 轮第 {} 次纠偏，错误 {} 项",
        safe(profile.name()),
        iteration,
        used,
        decision.repair().errors().size());
    return new RepairTurn(decision.repair(), used);
  }

  /** 一次纠偏安排：本轮的反馈与已用次数。 */
  private record RepairTurn(StructuredOutputRepair repair, int repairsUsed) {}

  private static SuspendedRunState snapshotState(
      Session session,
      List<ToolCallRequest> calls,
      int index,
      List<SuspendedRunState.CompletedToolCallResult> completed,
      RunSuspendException signal,
      int iteration,
      int maxIterations,
      long budget) {
    RunContext context = RunContext.current();
    long activeElapsed =
        context == null ? 0L : context.currentActiveElapsedMs(System.currentTimeMillis());
    long resolvedBudget =
        context != null && context.activeBudgetMs() > 0L ? context.activeBudgetMs() : budget;
    ToolGrant grant = context == null ? null : context.toolGrant();
    return new SuspendedRunState(
        SuspendedRunState.CURRENT_SCHEMA_VERSION,
        iteration,
        maxIterations,
        true,
        calls,
        index,
        completed,
        null,
        session == null ? 0L : session.historyVersion(),
        resolvedBudget,
        activeElapsed,
        System.currentTimeMillis(),
        SuspendedRunState.snapshot(grant));
  }

  /** 035 US3：一轮工具执行的结果——是否因取消 / 截止中止，以及本轮触发的重复失败停止决定。 */
  private record ToolRound(boolean halted, RepeatedFailureState.StopDecision repeatedFailureStop) {}

  /**
   * 执行本轮全部工具调用并回填会话，同时按 035 US3 观察重复失败。
   *
   * <p>判定发生在「整轮结果回填之后」，不在一轮中途：{@code Session} 里 ASSISTANT 的 {@code toolCalls} 与随后的 TOOL 结果
   * 必须整组配对（020 的硬约定），中途跳过后半段会留下未配对的调用。一轮里有多个调用时按模型原请求顺序观察，保证「连续」 的顺序口径与模型意图一致（并行批次也按原序回填）。
   *
   * @param repeatedFailures 本次运行的计数状态；null 表示未启用，零开销跳过
   * @return 取消 / 截止中止标记与本轮触发的停止决定
   */
  private ToolRound executeTools(
      Session session,
      Profile profile,
      List<ToolCallRequest> calls,
      RepeatedFailureState repeatedFailures) {
    int threshold = repeatedFailures == null ? 0 : profile.repeatedFailure().threshold();
    if (dispatcher == null) {
      List<CallOutcome> serial = new ArrayList<>(calls.size());
      for (ToolCallRequest call : calls) {
        checkpoint();
        ToolResult result = toolExecutor.execute(session.id(), call);
        session.appendToolResult(call.id(), call.name(), result);
        serial.add(new CallOutcome(call, result));
      }
      return new ToolRound(false, observeRound(repeatedFailures, serial, threshold));
    }
    ParallelToolDispatcher.DispatchOutcome outcome =
        dispatcher.dispatch(session.id(), profile, ToolGrant.effectiveFor(profile), calls, null);
    List<CallOutcome> observed = new ArrayList<>(outcome.results().size());
    for (ParallelToolDispatcher.DispatchedCallResult executed : outcome.results()) {
      session.appendToolResult(
          executed.request().id(), executed.request().name(), executed.result());
      observed.add(new CallOutcome(executed.request(), executed.result()));
    }
    if (outcome.skippedCount() > 0) {
      LOG.info("ReAct 工具派发中止：已执行={} 未启动={}", outcome.results().size(), outcome.skippedCount());
    }
    return new ToolRound(
        outcome.haltedEarly(), observeRound(repeatedFailures, observed, threshold));
  }

  /** 一次已回填会话的调用及其结果（035 US3 的观察输入）。 */
  private record CallOutcome(ToolCallRequest request, ToolResult result) {}

  /**
   * 按 {@code toolCallId} 把本轮完成的调用结果配回原始请求，恢复参数原文。
   *
   * <p>挂起快照只保存 ID / 工具名 / 结果（{@code argumentsJson} 不落快照），所以必须从本轮的 {@code calls} 回取；配不上的
   * （理论上不会发生）直接跳过，绝不用空参数冒充——那会让「等价参数」判据恒真。
   */
  private static List<CallOutcome> pairWithCalls(
      List<ToolCallRequest> calls, List<SuspendedRunState.CompletedToolCallResult> completed) {
    if (calls == null || completed == null || completed.isEmpty()) {
      return List.of();
    }
    List<CallOutcome> paired = new ArrayList<>(completed.size());
    for (SuspendedRunState.CompletedToolCallResult item : completed) {
      for (ToolCallRequest call : calls) {
        if (call.id() != null && call.id().equals(item.toolCallId())) {
          paired.add(new CallOutcome(call, item.result()));
          break;
        }
      }
    }
    return paired;
  }

  /** 035 US3：按原请求顺序观察整轮结果；返回本轮第一个停止决定（没有则 null）。 */
  private RepeatedFailureState.StopDecision observeRound(
      RepeatedFailureState state, List<CallOutcome> results, int threshold) {
    if (state == null) {
      return null;
    }
    for (CallOutcome executed : results) {
      RepeatedFailureState.StopDecision stop =
          observe(state, executed.request(), executed.result(), threshold);
      if (stop != null) {
        return stop;
      }
    }
    return null;
  }

  /**
   * 035 US3：观察一次调用；只有已启用、且工具确为只读时才推进计数。
   *
   * <p>只读性统一由 {@link ToolExecutor#isReadOnlyTool(String)} 判定（未注册 / 属性缺席时保守返回 false）——写工具不应被
   * 提前收尾，这是本规格的硬约束。
   */
  private RepeatedFailureState.StopDecision observe(
      RepeatedFailureState state, ToolCallRequest call, ToolResult result, int threshold) {
    if (state == null || call == null) {
      return null;
    }
    return state.observe(call, result, toolExecutor.isReadOnlyTool(call.name()), threshold);
  }

  /**
   * 执行一次模型步骤；装配了 032 协调器时由其负责分类、恢复与逐次审计。
   *
   * @param repairTurn 本轮是否为结构化输出纠偏轮（068）：是则把首次物理尝试的 {@code recovery_action} 记为 {@link
   *     RecoveryAction#STRUCTURED_OUTPUT_REPAIR}，让 {@code llm_calls} 能区分「模型故障恢复」与「输出纠偏」
   */
  private ModelStep modelStep(int turn, Session session, Profile profile, boolean repairTurn) {
    // 068：指定了 Schema 的运行先缓冲正文增量，等校验结论出来再决定是否对外发（见 DeltaBuffer）。
    // 是否要缓冲不能靠「是不是纠偏轮」判断：一轮是否收尾只有拿到完整响应才知道。
    DeltaBuffer buffer = buffersStreaming(profile) ? new DeltaBuffer() : null;
    if (recoveryCoordinator != null) {
      com.qualityos.core.recovery.ProviderRecoveryCoordinator.StepExecutionResult step =
          recoveryCoordinator.executeModelStep(
              turn,
              session,
              profile,
              (text, streaming) -> onDelta(buffer, turn, text, streaming),
              () -> emitModelRequested(turn),
              repairTurn
                  ? com.qualityos.core.recovery.RecoveryAction.STRUCTURED_OUTPUT_REPAIR
                  : null);
      return new ModelStep(step.finalPromptBuild(), step.response(), buffer);
    }
    // 041：预算组装放在事件之前——组装失败（BudgetExceededException）意味着零次模型调用，
    // 先宣告「正在请求模型」再失败会误导用户。
    PromptBuildResult built = promptBuilder.buildWithBudget(session, profile);
    emitModelRequested(turn);
    // 未装配协调器时也保留审计归因：没有 ProviderAttemptContext 时纠偏轮会被误读成普通请求
    // （单测与轻量装配都会走这条路径）。非纠偏轮不打开作用域，既有行为逐字节不变。
    ProviderResponse response;
    if (repairTurn) {
      try (com.qualityos.core.recovery.ProviderAttemptContext.Scope ignored =
          com.qualityos.core.recovery.ProviderAttemptContext.open(
              1, com.qualityos.core.recovery.RecoveryAction.STRUCTURED_OUTPUT_REPAIR)) {
        response = callProvider(buffer, turn, session, profile, built);
      }
    } else {
      response = callProvider(buffer, turn, session, profile, built);
    }
    return new ModelStep(built, response, buffer);
  }

  private ProviderResponse callProvider(
      DeltaBuffer buffer, int turn, Session session, Profile profile, PromptBuildResult built) {
    return providerService.chatStream(
        session.id(),
        profile,
        built.request(),
        (text, streaming) -> onDelta(buffer, turn, text, streaming),
        token());
  }

  /** 068：本次运行是否要求结构化输出（只有这种运行才需要缓冲正文，普通运行的流式行为逐字节不变）。 */
  private static boolean buffersStreaming(Profile profile) {
    return PromptBuilder.effectiveOutputSchema(profile) != null;
  }

  private static void onDelta(DeltaBuffer buffer, int turn, String text, boolean streaming) {
    if (buffer == null) {
      emitText(turn, text, streaming);
    } else {
      buffer.append(text);
    }
  }

  /** 校验通过或该轮本就要执行工具：把缓冲的正文作为一整段发出去。 */
  private static void flushDeltas(DeltaBuffer buffer, int turn) {
    if (buffer == null) {
      return;
    }
    String text = buffer.take();
    if (!text.isEmpty()) {
      emitText(turn, text, false);
    }
  }

  /**
   * 068：一次模型步骤的正文增量缓冲。
   *
   * <p><b>为什么需要</b>：结构化输出的合法性只能在完整正文到齐之后判定。边收边发会把一段最终可能被判为非法的 JSON
   * 提前送到用户界面与审计里——用户先看到「结果」，再看运行失败，等于把坏数据当交付物。因此指定 Schema 的运行把增量攒在这里：
   * 校验通过（或该轮本来就要执行工具）才一次性发出，校验失败则整段丢弃，只把错误路径交给纠偏轮。
   *
   * <p>只在单次模型步骤内使用，且始终在同一个执行线程上追加（provider 的流式回调是同步的），因此不需要加锁。
   */
  private static final class DeltaBuffer {

    private final StringBuilder text = new StringBuilder();

    private void append(String delta) {
      if (delta == null || delta.isEmpty()) {
        return;
      }
      text.append(delta);
    }

    /** 取走全部缓冲正文并清空。 */
    private String take() {
      String taken = text.toString();
      text.setLength(0);
      return taken;
    }
  }

  /**
   * 一次最终答复的判定结果：要么通过（可收尾），要么需要纠偏（携带下一轮反馈）。
   *
   * @param accepted 是否通过 Schema 校验（未声明 Schema 时恒 true）
   * @param repair 未通过时的纠偏反馈；{@code accepted == true} 时为 null
   */
  private record OutputDecision(boolean accepted, StructuredOutputRepair repair) {

    private static final OutputDecision ACCEPTED = new OutputDecision(true, null);
  }

  /**
   * 068：校验一次「无工具调用」的最终答复。
   *
   * <p><b>为什么非法草稿不落盘</b>：会话历史必须只记录真实发生过的对话（用户说了什么、调了哪些工具、最终交付了什么）。 把模型写错的 JSON
   * 追加进去会让下一轮的模型看到自己的错误示范，也会让审计与回放出现「交付物」假象——FR-004 明确要求失败草稿只存在 本次运行内。
   *
   * <p>纠偏次数用尽或无法再纠偏时直接抛 {@link StructuredOutputValidationException}：{@code RunCoordinator} 据此落
   * {@code FAILED / STRUCTURED_OUTPUT_INVALID}，绝不会先发一个 {@code COMPLETED} 再报错。
   *
   * @param repairsUsed 本运行已用掉的纠偏轮数
   * @param turn 当前轮次（用于纠偏提示词与日志）
   * @return 通过或需纠偏
   * @throws StructuredOutputValidationException 纠偏次数已用尽
   */
  private OutputDecision inspectFinalOutput(
      Profile profile, String reply, int repairsUsed, int turn) {
    OutputSchemaSpec spec = PromptBuilder.effectiveOutputSchema(profile);
    if (spec == null) {
      return OutputDecision.ACCEPTED;
    }
    StructuredOutputValidationResult result =
        StructuredOutputValidator.shared().validate(spec, reply);
    if (result.valid()) {
      RunContext context = RunContext.current();
      if (context != null) {
        context.structuredOutput(result.parsedJson());
        context.pendingRepair(null);
      }
      LOG.info(
          "结构化输出校验通过：profile={} schema={} 第 {} 轮 strippedFence={}",
          safe(profile.name()),
          spec.safeLabel(),
          turn,
          result.strippedFence());
      return OutputDecision.ACCEPTED;
    }
    if (repairsUsed >= spec.maxRepairAttempts()) {
      LOG.warn(
          "结构化输出纠偏用尽：profile={} schema={} 已纠偏 {} 次，错误 {} 项",
          safe(profile.name()),
          spec.safeLabel(),
          repairsUsed,
          result.errors().size());
      recordStructuredOutputErrors(result.errors());
      throw new StructuredOutputValidationException(result.errors());
    }
    StructuredOutputRepair repair =
        new StructuredOutputRepair(
            reply, result.errors(), repairsUsed + 1, spec.maxRepairAttempts());
    RunContext context = RunContext.current();
    if (context != null) {
      // 提前挂到运行上下文：即便本轮的提示词组装发生在下一轮循环开头，纠偏段也已经在场。
      context.pendingRepair(repair);
    }
    return new OutputDecision(false, repair);
  }

  /**
   * 068：指定了 Schema、却在轮数用尽时仍没拿到合规输出。
   *
   * <p>与纠偏用尽同一条终止路径（{@code FAILED / STRUCTURED_OUTPUT_INVALID}）：此时「转满轮数」并不是一个可交付的停止原因， 返回 {@link
   * RunStopReason#MAX_ITERATIONS} 会让上游把一次没有交付物的运行当成成功。
   */
  private static StructuredOutputValidationException maxIterationsOverflow(
      Profile profile, OutputDecision decision) {
    List<String> errors = decision.repair() == null ? List.of() : decision.repair().errors();
    LOG.warn("结构化输出因轮数用尽失败：profile={} 错误 {} 项", safe(profile.name()), errors.size());
    List<String> reported =
        errors.isEmpty() ? List.of("$: 达到最大轮数仍未给出符合 JSON Schema 的最终输出") : errors;
    recordStructuredOutputErrors(reported);
    return new StructuredOutputValidationException(reported);
  }

  /** 068：把最终失败原因挂到运行上下文，供 REST / CLI 在终态视图里给出 {@code errorDetail}。 */
  private static void recordStructuredOutputErrors(List<String> errors) {
    RunContext context = RunContext.current();
    if (context != null) {
      context.structuredOutputErrors(errors);
    }
  }

  private static String textOf(String content) {
    return content == null ? "" : content;
  }

  /**
   * 068：整段运行都没交出合规 JSON（一直调工具直到轮数用尽）。
   *
   * <p>同样按结构化输出失败收尾：返回 {@link RunStopReason#MAX_ITERATIONS} 会让上游把一次没有交付物的运行当成成功。
   */
  private static void failIfSchemaUnsatisfied(Profile profile) {
    failIfSchemaUnsatisfied(profile, "$: 达到最大轮数仍未给出符合 JSON Schema 的最终输出");
  }

  /** 068：声明了 Schema 却提前收尾（轮数耗尽 / 只读工具连续失败）的统一失败出口。 */
  private static void failIfSchemaUnsatisfied(Profile profile, String error) {
    if (PromptBuilder.effectiveOutputSchema(profile) == null) {
      return;
    }
    List<String> errors = List.of(error);
    recordStructuredOutputErrors(errors);
    throw new StructuredOutputValidationException(errors);
  }

  /** 068：本轮提示词已经带上纠偏段，清空运行上下文里的待注入反馈，避免下一次普通请求重复看到上一次的错误。 */
  private static void clearPendingRepair() {
    RunContext context = RunContext.current();
    if (context != null) {
      context.pendingRepair(null);
    }
  }

  /** 041：本轮即将发起模型调用；非终态事件，无运行上下文时静默跳过。 */
  private static void emitModelRequested(int turn) {
    RunContext context = RunContext.current();
    if (context == null || context.eventSink() == null) {
      return;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("turn", turn);
    context.eventSink().emit(RunEventType.MODEL_REQUESTED, payload);
  }

  private record ModelStep(
      PromptBuildResult build, ProviderResponse response, DeltaBuffer buffer) {}

  /**
   * 把上游真实 {@code promptTokens} 回传给估算器做在线校准。
   *
   * <p>{@code usage} 或 {@code promptTokens} 缺失时跳过——保持保守系数不变，绝不拿 0 或 null 污染校准（Edge Cases）。
   */
  private void recordUsage(Profile profile, PromptBuildResult built, ProviderResponse response) {
    Usage usage = response == null ? null : response.usage();
    if (usage == null || usage.promptTokens() == null || usage.promptTokens() <= 0) {
      return;
    }
    promptBuilder.recordActualUsage(
        profile, built.rawHeuristicPromptTokens(), usage.promptTokens());
  }

  /** CRLF 净化：Agent 名来自受信工作区文件，但仍按 AGENTS §5.3 的形态处理（Shape 固定，findsecbugs 只认 replaceAll 字面量）。 */
  private static String safe(String value) {
    return (value == null) ? null : value.replaceAll("[\r\n]", "_");
  }

  private static void checkpoint() {
    RunContext context = RunContext.current();
    if (context != null && context.cancellationToken() != null) {
      context.cancellationToken().throwIfCancelled();
    }
  }

  private static com.qualityos.core.run.CancellationToken token() {
    RunContext context = RunContext.current();
    return context == null ? null : context.cancellationToken();
  }

  private static void emitText(int turn, String text, boolean streaming) {
    RunContext context = RunContext.current();
    if (context == null || context.eventSink() == null || text == null || text.isEmpty()) {
      return;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("text", text);
    payload.put("turn", turn);
    payload.put("streaming", streaming);
    context.eventSink().emit(RunEventType.TEXT_DELTA, payload);
  }

  private static ToolCallRequest identify(ToolCallRequest call, int turn, int index) {
    if (call.id() != null && !call.id().isBlank()) {
      return call;
    }
    String runId = RunContext.currentRunId();
    String prefix = (runId == null || runId.isBlank()) ? "local" : runId;
    return new ToolCallRequest(
        "call-" + prefix + "-" + turn + "-" + index, call.name(), call.argumentsJson());
  }

  /** 为本轮所有调用补齐唯一 ID（模型未给时按轮次与下标派生），保持原序。 */
  private static List<ToolCallRequest> identifyAll(List<ToolCallRequest> calls, int turn) {
    List<ToolCallRequest> identified = new java.util.ArrayList<>(calls.size());
    for (int index = 0; index < calls.size(); index++) {
      identified.add(identify(calls.get(index), turn, index));
    }
    return identified;
  }
}

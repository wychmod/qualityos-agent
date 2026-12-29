package com.qualityos.core.run;

import com.qualityos.core.profile.ProfileContext;
import com.qualityos.core.tool.ToolGrant;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** 当前线程正在执行的运行。普通 ThreadLocal，关闭时恢复原值。 */
public final class RunContext {

  private static final ThreadLocal<RunContext> CURRENT = new ThreadLocal<>();

  private final String runId;
  private final String parentRunId;
  private final String sessionId;
  private final String entryPoint;
  private final RunMode mode;
  private volatile Instant deadlineAt;
  private final CancellationToken cancellationToken;
  private final RunEventSink eventSink;
  private final AtomicBoolean textEmitted = new AtomicBoolean();
  private final AtomicInteger turn = new AtomicInteger(1);

  /** PRD-Q04：运行属主主体标识（来自 RunRecord.ownerPrincipalId，供工具截图等自动入库资源绑定属主）。 */
  private volatile String ownerPrincipalId;

  /** 022：Web 交互运行显式开启；默认关闭保持 018 既有行为。 */
  private volatile boolean interactiveEnabled;

  /** 022：等人类输入的独立期限；null 表示使用配置默认值。 */
  private volatile java.time.Duration waitTimeout;

  /** 022：本次运行的交互策略。 */
  private volatile com.qualityos.core.interaction.InteractionPolicy interactionPolicy;

  /** 022：已累计的活跃执行时长（毫秒），只含已结束的活动段，等待期不计入。 */
  private volatile long activeElapsedMs;

  /** 022：本次运行的活跃预算（毫秒）。0 表示尚未写入，调用方回落 60 秒。 */
  private volatile long activeBudgetMs;

  /**
   * 051：本轮用户点名的已绑定 Skill（绑定目录名，去重保序）。
   *
   * <p>挂在运行上下文而不是会话上，是因为它天生就是「单轮」语义：一个运行生命周期结束即失效，不会被写进 {@code
   * sessions.messages_json}，也不需要任何清空动作。默认空表 = 模型按绑定清单自主选择（改动前行为）。
   */
  private volatile java.util.List<String> selectedSkills = java.util.List.of();

  /**
   * 058：恢复时缺结果、需要在模型可见副本里补中断说明的调用标识。
   *
   * <p>挂在运行上下文而不是会话上：它天生是「这一次恢复」的语义，会话历史一个字节都不改；重复恢复也不会重复补写， 因为说明是组装提示词时按标识现算的，从不落库。默认空集 = 不做任何补写（与
   * 057 行为一致）。
   */
  private volatile java.util.Set<String> resumeNoticeToolCallIds = java.util.Set.of();

  /** 022：当前活动段起点（epoch 毫秒）。0 表示不在活动段（等待或尚未开始）。 */
  private volatile long segmentStartedAtEpochMs;

  /**
   * 068：本次运行的期望结构化输出规格；null 表示自由文本（既有行为）。
   *
   * <p>挂在运行上下文而不是会话上：跟 {@link #selectedSkills()} 同理，它是「这一次运行」的语义，不进 {@code
   * sessions.messages_json}，运行结束即失效，也不需要任何清空动作。
   */
  private volatile com.qualityos.core.schema.OutputSchemaSpec outputSchema;

  /**
   * 068：终态通过 Schema 校验后的解析结果；null 表示本运行没有结构化输出（含失败 / 未指定 Schema）。
   *
   * <p>只在校验成功的那一瞬写入，因此「非 null」严格等价于「这次运行交付了合规 JSON」。
   */
  private volatile com.fasterxml.jackson.databind.JsonNode structuredOutput;

  /**
   * 068：待发给模型的纠偏反馈；null 表示本轮不是纠偏轮。
   *
   * <p>与 {@link #structuredOutput} 同样挂在运行上下文：非法草稿只在本运行的生命周期内存在，既不进 {@code
   * sessions.messages_json}，也不会被下一个运行看到。校验通过或被放弃时立即清空。
   */
  private volatile com.qualityos.core.schema.StructuredOutputRepair pendingRepair;

  /**
   * 068：结构化输出最终失败时的字段路径清单（已脱敏、有界）；null 表示没有这类失败。
   *
   * <p>与 {@link #structuredOutput} 互斥：一次运行要么交付合规 JSON，要么带着这份原因失败。挂在运行上下文是为了让 REST / CLI 在终态视图里直接给出
   * {@code errorDetail}，而不必解析异常文本。
   */
  private volatile java.util.List<String> structuredOutputErrors;

  /**
   * 021：本次运行的工具授权。为 null 时按 Profile 派生（前向兼容）；审批 / 委派 / Hook 等后续规格通过 {@link #narrowToolGrant}
   * 原子收窄，执行期每次调用读取最新值。
   */
  private final AtomicReference<ToolGrant> toolGrant = new AtomicReference<>();

  /** PRD-Q05：本次运行的轮数上限覆盖值；null 表示沿用 Profile 默认。 */
  private volatile Integer maxIterationsOverride;

  /** 071：从根到当前 Agent 的委派链。根运行为空，子运行在受理后写入。 */
  private volatile java.util.List<String> delegationChain = java.util.List.of();

  /**
   * PRD-Q05：生效的轮数上限——有覆盖值用覆盖值，否则回落 Profile 默认。
   *
   * @param profileDefault 调用方从 Profile 取到的默认上限
   * @return 本次运行真正生效的上限
   */
  public int effectiveMaxIterations(int profileDefault) {
    Integer override = maxIterationsOverride;
    return override == null ? profileDefault : override;
  }

  /** PRD-Q05：当前线程生效的轮数上限（无运行上下文时返回 {@code profileDefault}）。 */
  public static int currentMaxIterations(int profileDefault) {
    RunContext current = CURRENT.get();
    return current == null ? profileDefault : current.effectiveMaxIterations(profileDefault);
  }

  public RunContext(
      String runId,
      String parentRunId,
      String sessionId,
      String entryPoint,
      RunMode mode,
      Instant deadlineAt,
      CancellationToken cancellationToken,
      RunEventSink eventSink) {
    this.runId = runId;
    this.parentRunId = parentRunId;
    this.sessionId = sessionId;
    this.entryPoint = entryPoint;
    this.mode = mode == null ? RunMode.NORMAL : mode;
    this.deadlineAt = deadlineAt;
    this.cancellationToken = cancellationToken;
    this.eventSink = eventSink;
  }

  public String runId() {
    return runId;
  }

  public String parentRunId() {
    return parentRunId;
  }

  /** 071：当前委派链的不可变副本。根运行为空列表。 */
  public java.util.List<String> delegationChain() {
    java.util.List<String> chain = delegationChain;
    return chain == null ? java.util.List.of() : java.util.List.copyOf(chain);
  }

  /** 071：安装委派链。{@code null} 视为空链。 */
  public void delegationChain(java.util.List<String> chain) {
    this.delegationChain =
        (chain == null || chain.isEmpty()) ? java.util.List.of() : java.util.List.copyOf(chain);
  }

  public String sessionId() {
    return sessionId;
  }

  public String entryPoint() {
    return entryPoint;
  }

  public RunMode mode() {
    return mode;
  }

  public Instant deadlineAt() {
    return deadlineAt;
  }

  /** 022：恢复时按剩余活动预算刷新本段截止时间。 */
  public void deadlineAt(Instant next) {
    this.deadlineAt = next;
  }

  public CancellationToken cancellationToken() {
    return cancellationToken;
  }

  public RunEventSink eventSink() {
    return eventSink;
  }

  public boolean hasEmittedText() {
    return textEmitted.get();
  }

  public void markTextEmitted() {
    textEmitted.set(true);
  }

  public int turn() {
    return turn.get();
  }

  public void turn(int value) {
    turn.set(Math.max(value, 1));
  }

  /** PRD-Q04：运行属主主体标识；本地无认证模式可为 null。 */
  public String ownerPrincipalId() {
    return ownerPrincipalId;
  }

  /** PRD-Q04：绑定运行属主主体标识。 */
  public void ownerPrincipalId(String value) {
    this.ownerPrincipalId = value;
  }

  public boolean interactiveEnabled() {
    return interactiveEnabled;
  }

  public void interactiveEnabled(boolean enabled) {
    this.interactiveEnabled = enabled;
  }

  public java.time.Duration waitTimeout() {
    return waitTimeout;
  }

  public void waitTimeout(java.time.Duration value) {
    this.waitTimeout = value;
  }

  public com.qualityos.core.interaction.InteractionPolicy interactionPolicy() {
    return interactionPolicy;
  }

  public void interactionPolicy(com.qualityos.core.interaction.InteractionPolicy value) {
    this.interactionPolicy = value;
  }

  public long activeElapsedMs() {
    return activeElapsedMs;
  }

  public void activeElapsedMs(long value) {
    this.activeElapsedMs = Math.max(0L, value);
  }

  public long activeBudgetMs() {
    return activeBudgetMs;
  }

  public void activeBudgetMs(long value) {
    this.activeBudgetMs = Math.max(0L, value);
  }

  public long segmentStartedAtEpochMs() {
    return segmentStartedAtEpochMs;
  }

  public void segmentStartedAtEpochMs(long value) {
    this.segmentStartedAtEpochMs = Math.max(0L, value);
  }

  /**
   * 截至 {@code nowEpochMs} 的活跃耗时：已结束活动段加上当前未关闭的活动段。
   *
   * @param nowEpochMs 当前时刻的 epoch 毫秒
   * @return 不含等待期的累计毫秒
   */
  public long currentActiveElapsedMs(long nowEpochMs) {
    long elapsed = activeElapsedMs;
    if (segmentStartedAtEpochMs > 0L && nowEpochMs > segmentStartedAtEpochMs) {
      elapsed += nowEpochMs - segmentStartedAtEpochMs;
    }
    return elapsed;
  }

  /**
   * 051：本轮点名的 Skill 名（不可变，默认空表）。
   *
   * <p>返回只读副本而不是字段本身：字段虽然只存 {@link java.util.List#copyOf} 的结果，但对外暴露字段引用
   * 会让「只读」变成调用方需要相信的约定，而不是类型层面的保证。
   */
  public java.util.List<String> selectedSkills() {
    return java.util.List.copyOf(selectedSkills);
  }

  /**
   * 051：设置本轮点名的 Skill。
   *
   * <p>传 {@code null} 或空表等价于「未点名」。调用方须在受理之后、组装提示之前设置一次；运行上下文销毁即失效， 因此下一轮普通提问自然回到自动选择。
   *
   * @param skills 已通过绑定校验的目录名（去重保序）
   */
  public void selectedSkills(java.util.List<String> skills) {
    this.selectedSkills =
        (skills == null || skills.isEmpty()) ? java.util.List.of() : java.util.List.copyOf(skills);
  }

  /**
   * 058：本次恢复需要补中断说明的调用标识（不可变副本，默认空集）。
   *
   * @return 调用标识集合
   */
  public java.util.Set<String> resumeNoticeToolCallIds() {
    return java.util.Set.copyOf(resumeNoticeToolCallIds);
  }

  /**
   * 058：设置本次恢复需要补中断说明的调用标识。
   *
   * <p>传 null 或空集等价于「不补写」。调用方须在恢复受理之后、组装提示之前设置一次；运行上下文销毁即失效。
   *
   * @param toolCallIds 缺结果的调用标识
   */
  public void resumeNoticeToolCallIds(java.util.Set<String> toolCallIds) {
    this.resumeNoticeToolCallIds =
        (toolCallIds == null || toolCallIds.isEmpty())
            ? java.util.Set.of()
            : java.util.Set.copyOf(toolCallIds);
  }

  /**
   * PRD-Q05：本次运行的轮数上限覆盖值；{@code null} 表示沿用 {@code Profile.settings().maxIterations()}。
   *
   * <p>挂在运行上下文而不是写回 Profile：{@code Profile} 由注册表全局共享，一次异步请求申请 50 轮不应让同一 Agent 的所有并发运行
   * 都跟着放宽上限。挂在运行期语义上，运行结束即失效。
   */
  public Integer maxIterationsOverride() {
    return maxIterationsOverride;
  }

  /**
   * PRD-Q05：设置本次运行的轮数上限覆盖值。
   *
   * @param value 上限；{@code null} 或非正值等价于「沿用 Profile 默认」
   */
  public void maxIterationsOverride(Integer value) {
    this.maxIterationsOverride = (value == null || value <= 0) ? null : value;
  }

  /** 021：当前运行的工具授权；未显式设置时返回 null（调用方按 Profile 派生）。 */
  public ToolGrant toolGrant() {
    return toolGrant.get();
  }

  /** 021：设置本次运行的工具授权（初始化或整体替换）。 */
  public void toolGrant(ToolGrant grant) {
    toolGrant.set(grant);
  }

  /** 021：原子收窄本次运行授权。传入 {@code narrower} 返回的新授权必须仍是旧授权的子集语义由调用方保证； 这里用 CAS 防止两个并发收窄互相覆盖。 */
  public ToolGrant narrowToolGrant(java.util.function.UnaryOperator<ToolGrant> narrower) {
    return toolGrant.updateAndGet(
        current ->
            narrower.apply(
                current != null ? current : ToolGrant.fromProfile(ProfileContext.current())));
  }

  /**
   * 068：本次运行的期望结构化输出规格；null 表示自由文本。
   *
   * <p>取值优先级由入口层决定（显式请求 &gt; {@code AGENT.md} 的 {@code output_schema} &gt; 无），本类只承载结果。
   */
  public com.qualityos.core.schema.OutputSchemaSpec outputSchema() {
    return outputSchema;
  }

  /** 068：设置本次运行的结构化输出规格；传 null 等价于「自由文本」。 */
  public void outputSchema(com.qualityos.core.schema.OutputSchemaSpec spec) {
    this.outputSchema = spec;
  }

  /**
   * 068：已通过 Schema 校验的解析结果（不可变视图）。
   *
   * <p>返回 {@link com.fasterxml.jackson.databind.JsonNode#deepCopy()}：调用方可能把它交给序列化器或再加工，
   * 直接暴露内部节点会让「只读」变成需要相信的约定，而不是类型层面的保证。
   *
   * @return 合规 JSON 的独立副本；本运行没有结构化输出时为 null
   */
  public com.fasterxml.jackson.databind.JsonNode structuredOutput() {
    com.fasterxml.jackson.databind.JsonNode current = structuredOutput;
    return current == null ? null : current.deepCopy();
  }

  /**
   * 068：记录已通过校验的解析结果。
   *
   * <p>只由 {@code ReActLoop} 在「最后一次校验成功」的那一瞬调用；存的是独立副本，后续模型输出不会改动它。
   *
   * @param node 校验通过的节点（可空，等价于清空）
   */
  public void structuredOutput(com.fasterxml.jackson.databind.JsonNode node) {
    this.structuredOutput = node == null ? null : node.deepCopy();
  }

  /**
   * 068：本轮纠偏反馈；{@code null} 表示本轮是普通轮（或纠偏已结束）。
   *
   * @return 待注入的纠偏段落数据
   */
  public com.qualityos.core.schema.StructuredOutputRepair pendingRepair() {
    return pendingRepair;
  }

  /**
   * 068：设置 / 清空本轮纠偏反馈。
   *
   * <p>由 {@code ReActLoop} 在校验失败之后、下一次模型调用之前写入；校验通过、放弃或运行结束时清空。传 {@code null}
   * 等价于「本轮不纠偏」，因此普通运行的提示词逐字节不变。
   *
   * @param repair 纠偏反馈
   */
  public void pendingRepair(com.qualityos.core.schema.StructuredOutputRepair repair) {
    this.pendingRepair = repair;
  }

  /**
   * 068：结构化输出最终失败的字段路径清单（不可变副本；未失败时为空表）。
   *
   * @return 已脱敏、条数有界的错误清单
   */
  public java.util.List<String> structuredOutputErrors() {
    java.util.List<String> errors = structuredOutputErrors;
    return errors == null ? java.util.List.of() : java.util.List.copyOf(errors);
  }

  /**
   * 068：记录结构化输出最终失败的字段路径清单。
   *
   * <p>由 {@code ReActLoop} 在抛 {@code StructuredOutputValidationException} 之前写入；传 null / 空表等价于清除。
   *
   * @param errors 失败原因清单
   */
  public void structuredOutputErrors(java.util.List<String> errors) {
    this.structuredOutputErrors =
        (errors == null || errors.isEmpty()) ? null : java.util.List.copyOf(errors);
  }

  /** 当前运行；没有上下文时返回 null。 */
  public static RunContext current() {
    return CURRENT.get();
  }

  /** 当前 runId；没有上下文时返回 null。 */
  public static String currentRunId() {
    RunContext current = CURRENT.get();
    return current == null ? null : current.runId;
  }

  /** 安装运行上下文，关闭时恢复。传入 null 表示本作用域内没有运行。 */
  public static Scope open(RunContext context) {
    RunContext previous = CURRENT.get();
    if (context == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(context);
    }
    return new Scope(previous);
  }

  /** 运行上下文作用域。 */
  public static final class Scope implements AutoCloseable {

    private final RunContext previous;

    private Scope(RunContext previous) {
      this.previous = previous;
    }

    @Override
    public void close() {
      if (previous == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(previous);
      }
    }
  }
}

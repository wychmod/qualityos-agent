package com.qualityos.core.react;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.qualityos.core.profile.Profile;
import com.qualityos.core.prompt.PromptBuildResult;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.FinishReason;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.recovery.ClassifiedProviderFailure;
import com.qualityos.core.recovery.FailureCategory;
import com.qualityos.core.recovery.ProviderAttemptContext;
import com.qualityos.core.recovery.ProviderErrorClassifier;
import com.qualityos.core.recovery.ProviderRecoveryCoordinator;
import com.qualityos.core.recovery.RecoveryAction;
import com.qualityos.core.recovery.RecoveryPolicy;
import com.qualityos.core.recovery.RecoveryReasonCode;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunEventSink;
import com.qualityos.core.run.RunEventType;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunStopReason;
import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.schema.StructuredOutputValidationException;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.MessageRole;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionMessage;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 068 / TC-Q03-01 ~ TC-Q03-03：{@link ReActLoop} 的结构化输出硬契约。
 *
 * <p>三条最容易退化的性质被分别钉住：(1) 合规输出直接收尾且无额外模型调用；(2) 非法草稿只触发**有界**纠偏——纠偏轮带 {@link
 * RecoveryAction#STRUCTURED_OUTPUT_REPAIR} 归因、不重跑任何工具、且绝不写进会话历史、也绝不作为正文发出去；(3) 纠偏用尽一律抛 {@link
 * StructuredOutputValidationException}（终态由 {@code RunCoordinator} 落 {@code FAILED /
 * STRUCTURED_OUTPUT_INVALID}），绝不以 {@code COMPLETED} 冒充成功。
 *
 * <p>组合回归覆盖 032 的截断续写：续写补齐后的完整正文才是被校验的对象，纠偏归因也不会被 {@code CONTINUE_TRUNCATED} 覆盖成 {@code NONE}。
 */
@ExtendWith(MockitoExtension.class)
class ReActStructuredOutputTest {

  private static final String SESSION_ID = "s-q03";
  private static final String PROFILE = "qa-triage";
  private static final String TOOL_CALL_ID = "c-1";

  /** 与内置 {@code qa.failure_triage.v1} 对得上的合法样本（证据是对象数组，动作取自枚举）。 */
  private static final String VALID_TRIAGE =
      "{\"category\":\"PRODUCT_BUG\",\"confidence\":0.9,\"summary\":\"空指针\","
          + "\"rootCauseEvidence\":[{\"source\":\"build.log\",\"excerpt\":\"NPE at CartService\"}],"
          + "\"recommendedAction\":\"CREATE_BUG\"}";

  /** 枚举非法 + 空证据数组的草稿（触发 {@code $.category} 与 {@code $.rootCauseEvidence} 两类错误）。 */
  private static final String INVALID_TRIAGE =
      "{\"category\":\"NOT_A_CATEGORY\",\"confidence\":0.4,\"summary\":\"存疑\","
          + "\"rootCauseEvidence\":[],\"recommendedAction\":\"NOPE\"}";

  @Mock PromptBuilder promptBuilder;

  @Mock ToolExecutor toolExecutor;

  @BeforeEach
  void stubPromptBuilder() {
    lenient().when(promptBuilder.buildWithBudget(any(), any())).thenReturn(assembled());
  }

  @Test
  @DisplayName("TC-Q03-01：1 次只读工具后直接给出合规 JSON → COMPLETED，结构化输出可读取，零纠偏轮")
  void validOutputAfterOneToolCompletesWithoutRepair() {
    when(toolExecutor.execute(eq(SESSION_ID), any())).thenReturn(ToolResult.success("堆栈已读取"));
    RecordingSink sink = new RecordingSink();
    ScriptedProvider provider = new ScriptedProvider(wantsTool(), reply(VALID_TRIAGE));
    Session session = session();

    ReActLoop.ReActOutcome.Finished finished;
    try (RunContext.Scope ignored = runContext(sink)) {
      finished = loop(provider).runWithReason(session, "分析这次失败", profile(2));

      assertThat(finished.stopReason()).isEqualTo(RunStopReason.NATURAL);
      assertThat(finished.reply()).isEqualTo(VALID_TRIAGE);
      assertThat(RunContext.current().structuredOutput()).isNotNull();
      assertThat(RunContext.current().structuredOutput().get("category").asText())
          .isEqualTo("PRODUCT_BUG");
    }

    // 1 次工具轮 + 1 次最终答复 = 2 次模型调用，没有任何纠偏轮。
    assertThat(provider.calls()).isEqualTo(2);
    assertThat(provider.actions()).containsExactly("NONE", "NONE");
    verify(toolExecutor, times(1)).execute(eq(SESSION_ID), any());
    assertThat(session.messages()).hasSize(4);
    assertThat(session.messages().get(3).role()).isEqualTo(MessageRole.ASSISTANT);
    assertThat(session.messages().get(3).content()).isEqualTo(VALID_TRIAGE);
  }

  @Test
  @DisplayName("TC-Q03-02：首轮非法 → 一次纠偏（归因 STRUCTURED_OUTPUT_REPAIR、工具不重跑、历史干净）后收尾")
  void invalidFirstDraftIsRepairedWithoutReplayingTools() {
    when(toolExecutor.execute(eq(SESSION_ID), any())).thenReturn(ToolResult.success("日志已读取"));
    RecordingSink sink = new RecordingSink();
    ScriptedProvider provider =
        new ScriptedProvider(wantsTool(), reply(INVALID_TRIAGE), reply(VALID_TRIAGE));
    Session session = session();

    ReActLoop.ReActOutcome.Finished finished;
    try (RunContext.Scope ignored = runContext(sink)) {
      finished = loop(provider).runWithReason(session, "分析这次失败", profile(4));

      assertThat(finished.stopReason()).isEqualTo(RunStopReason.NATURAL);
      assertThat(finished.reply()).isEqualTo(VALID_TRIAGE);
      assertThat(RunContext.current().structuredOutput()).isNotNull();
    }

    // 工具轮 + 非法草稿 + 纠偏轮 = 3 次模型调用；默认 maxRepairAttempts=2，只用了 1 次。
    assertThat(provider.calls()).isEqualTo(3);
    assertThat(provider.actions()).containsExactly("NONE", "NONE", "STRUCTURED_OUTPUT_REPAIR");
    // 工具没有被重跑，会话历史里没有非法草稿。
    verify(toolExecutor, times(1)).execute(eq(SESSION_ID), any());
    assertThat(session.messages()).hasSize(4);
    assertThat(contents(session)).doesNotContain(INVALID_TRIAGE);
    assertThat(contents(session)).contains(VALID_TRIAGE);
    // 非法草稿从未作为正文增量发给用户（抑制流式坏 JSON）。
    assertThat(sink.texts()).doesNotContain(INVALID_TRIAGE);
  }

  @Test
  @DisplayName("TC-Q03-03：连续非法耗尽纠偏 → 抛 STRUCTURED_OUTPUT_INVALID，绝不返回 COMPLETED")
  void exhaustedRepairFailsWithStructuredOutputInvalid() {
    when(toolExecutor.execute(eq(SESSION_ID), any())).thenReturn(ToolResult.success("日志已读取"));
    RecordingSink sink = new RecordingSink();
    ScriptedProvider provider =
        new ScriptedProvider(
            wantsTool(), reply(INVALID_TRIAGE), reply(INVALID_TRIAGE), reply(INVALID_TRIAGE));
    Session session = session();

    try (RunContext.Scope ignored = runContext(sink)) {
      assertThatThrownBy(() -> loop(provider).runWithReason(session, "分析这次失败", profile(10)))
          .isInstanceOfSatisfying(
              StructuredOutputValidationException.class,
              invalid -> {
                assertThat(invalid.validationErrors()).isNotEmpty();
                assertThat(invalid.validationErrors())
                    .anyMatch(entry -> entry.contains("$.category"));
              });
      // 曾解析出的中间草稿绝不留在运行上下文里冒充交付物。
      assertThat(RunContext.current().structuredOutput()).isNull();
    }

    // 首次非法 + 2 次纠偏 = 3 次无效答复后立即失败（第 4 次「碰运气」的模型调用不会发生）。
    assertThat(provider.calls()).isEqualTo(4);
    assertThat(provider.actions())
        .containsExactly("NONE", "NONE", "STRUCTURED_OUTPUT_REPAIR", "STRUCTURED_OUTPUT_REPAIR");
    assertThat(session.messages()).hasSize(3);
    assertThat(contents(session)).doesNotContain(INVALID_TRIAGE);
  }

  @Test
  @DisplayName("TC-Q03-03：纠偏预算被 maxIterations 截断时同样以 STRUCTURED_OUTPUT_INVALID 失败")
  void repairBudgetLimitedByMaxIterationsStillFails() {
    ScriptedProvider provider = new ScriptedProvider(reply(INVALID_TRIAGE), reply(INVALID_TRIAGE));

    try (RunContext.Scope ignored = runContext(new RecordingSink())) {
      // maxIterations=2：第 1 轮非法 → 纠偏；第 2 轮仍非法 → 没有下一轮可用，必须立刻失败。
      assertThatThrownBy(() -> loop(provider).runWithReason(session(), "q", profile(2)))
          .isInstanceOf(StructuredOutputValidationException.class);
      assertThat(provider.calls()).isEqualTo(2);
    }
  }

  @Test
  @DisplayName("回归：未声明 Schema 的运行行为不变（不校验、不纠偏、直接收尾）")
  void runsWithoutSchemaKeepLegacyBehavior() {
    ScriptedProvider provider = new ScriptedProvider(reply("随便一段自由文本"));

    ReActLoop.ReActOutcome.Finished finished;
    try (RunContext.Scope ignored = runContext(new RecordingSink())) {
      finished = loop(provider).runWithReason(session(), "q", profileWithoutSchema(3));
      assertThat(RunContext.current().structuredOutput()).isNull();
    }

    assertThat(finished.reply()).isEqualTo("随便一段自由文本");
    assertThat(provider.calls()).isEqualTo(1);
  }

  @Test
  @DisplayName("组合回归（032）：截断续写补齐的完整正文再校验，最终仍以合规 JSON 收尾")
  void truncatedThenContinuedTextIsValidatedAsOneDocument() {
    String truncated = VALID_TRIAGE.substring(0, VALID_TRIAGE.length() / 2);
    String remainder = VALID_TRIAGE.substring(VALID_TRIAGE.length() / 2);
    ScriptedProvider provider =
        new ScriptedProvider(
            new ProviderResponse(truncated, List.of(), null, FinishReason.LENGTH),
            new ProviderResponse(remainder, List.of(), null, FinishReason.STOP));

    ReActLoop.ReActOutcome.Finished finished;
    try (RunContext.Scope ignored = runContext(new RecordingSink())) {
      finished = loop(provider, truncationRecovery()).runWithReason(session(), "q", profile(3));
      assertThat(RunContext.current().structuredOutput()).isNotNull();
    }

    // 032 的续写把两段拼成完整文档，068 的校验针对拼接结果而不是半段。
    assertThat(finished.reply()).isEqualTo(VALID_TRIAGE);
    assertThat(provider.actions()).containsExactly("NONE", "CONTINUE_TRUNCATED");
  }

  @Test
  @DisplayName("组合回归（032）：续写补齐后仍不合规时，纠偏轮归因不被 NONE 覆盖")
  void repairAfterTruncationKeepsItsOwnAttribution() {
    // 第一次响应用 LENGTH 结束、续写仍不合规：续写轮是 CONTINUE_TRUNCATED，随后的纠偏轮必须是
    // STRUCTURED_OUTPUT_REPAIR（而不是被协调器重置回 NONE）。
    String invalidHalf = INVALID_TRIAGE.substring(0, INVALID_TRIAGE.length() / 2);
    String invalidRest = INVALID_TRIAGE.substring(INVALID_TRIAGE.length() / 2);
    ScriptedProvider provider =
        new ScriptedProvider(
            new ProviderResponse(invalidHalf, List.of(), null, FinishReason.LENGTH),
            new ProviderResponse(invalidRest, List.of(), null, FinishReason.STOP),
            reply(VALID_TRIAGE));

    try (RunContext.Scope ignored = runContext(new RecordingSink())) {
      ReActLoop.ReActOutcome.Finished finished =
          loop(provider, truncationRecovery()).runWithReason(session(), "q", profile(4));
      assertThat(finished.reply()).isEqualTo(VALID_TRIAGE);
      assertThat(RunContext.current().structuredOutput()).isNotNull();
    }

    assertThat(provider.actions())
        .containsExactly("NONE", "CONTINUE_TRUNCATED", "STRUCTURED_OUTPUT_REPAIR");
  }

  @Test
  @DisplayName("交互循环（068）：纠偏轮返回工具调用后，下一轮不再被误标为 STRUCTURED_OUTPUT_REPAIR")
  void interactiveRepairTurnReturningToolKeepsNextTurnAttributionClean() {
    when(toolExecutor.executeInteractive(eq(SESSION_ID), any()))
        .thenReturn(ToolResult.success("日志已读取"));
    ScriptedProvider provider =
        new ScriptedProvider(reply(INVALID_TRIAGE), wantsTool(), reply(VALID_TRIAGE));

    try (RunContext.Scope ignored = runContext(new RecordingSink())) {
      ReActLoop.ReActOutcome outcome = loop(provider).runInterruptible(session(), "q", profile(5));
      assertThat(outcome).isInstanceOf(ReActLoop.ReActOutcome.Finished.class);
      ReActLoop.ReActOutcome.Finished finished = (ReActLoop.ReActOutcome.Finished) outcome;
      assertThat(finished.reply()).isEqualTo(VALID_TRIAGE);
      assertThat(RunContext.current().structuredOutput()).isNotNull();
    }

    assertThat(provider.actions()).containsExactly("NONE", "STRUCTURED_OUTPUT_REPAIR", "NONE");
  }

  @Test
  @DisplayName("只读工具连续重复失败提前收尾时，声明了 Schema 的运行必须失败而不是 COMPLETED")
  void repeatedReadOnlyFailureWithSchemaFailsInsteadOfCompleting() {
    when(toolExecutor.execute(eq(SESSION_ID), any()))
        .thenReturn(ToolResult.failure("路径不存在", false));
    when(toolExecutor.isReadOnlyTool("read_file")).thenReturn(true);
    ScriptedProvider provider =
        new ScriptedProvider(
            wants(new ToolCallRequest("c-1", "read_file", "{\"path\":\"a.log\"}")),
            wants(new ToolCallRequest("c-2", "read_file", "{\"path\":\"a.log\"}")));

    try (RunContext.Scope ignored = runContext(new RecordingSink())) {
      assertThatThrownBy(
              () -> loop(provider).runWithReason(session(), "分析这次失败", repeatedFailureProfile()))
          .isInstanceOfSatisfying(
              StructuredOutputValidationException.class,
              invalid ->
                  assertThat(invalid.validationErrors()).anyMatch(entry -> entry.contains("重复失败")));
      assertThat(RunContext.current().structuredOutput()).isNull();
      assertThat(RunContext.current().structuredOutputErrors()).isNotEmpty();
    }

    assertThat(provider.calls()).isEqualTo(2);
  }

  // ---------------------------------------------------------------- fixtures

  private ReActLoop loop(ProviderService provider) {
    // 装配恢复协调器：纠偏轮必须能把 STRUCTURED_OUTPUT_REPAIR 传进 ProviderAttemptContext。
    return loop(provider, RecoveryPolicy.disabledDefaults());
  }

  private ReActLoop loop(ProviderService provider, RecoveryPolicy policy) {
    return new ReActLoop(
        provider,
        promptBuilder,
        toolExecutor,
        null,
        new ProviderRecoveryCoordinator(
            provider,
            promptBuilder,
            new TruncationClassifier(),
            policy,
            com.qualityos.core.prompt.ContextBudgetPolicy.defaults(),
            (duration, deadlineAt, cancellationToken) -> true,
            Clock.fixed(Instant.parse("2026-12-28T00:00:00Z"), ZoneOffset.UTC),
            new SensitiveDataSanitizer(List.of())),
        new SensitiveDataSanitizer(List.of()));
  }

  /** 只启用「输出截断续写」的恢复策略（组合回归用）。 */
  private static RecoveryPolicy truncationRecovery() {
    return new RecoveryPolicy(
        true,
        1,
        Duration.ofMillis(500),
        Duration.ofSeconds(60),
        RecoveryPolicy.disabledDefaults().rateLimit(),
        RecoveryPolicy.disabledDefaults().contextTooLong(),
        new RecoveryPolicy.OutputTruncatedPolicy(true, 128, 4));
  }

  private static RunContext.Scope runContext(RunEventSink sink) {
    return RunContext.open(
        new RunContext(
            "r-q03",
            null,
            SESSION_ID,
            "cli",
            RunMode.NORMAL,
            Instant.parse("2026-12-28T00:10:00Z"),
            new CancellationToken(),
            sink));
  }

  private static PromptBuildResult assembled() {
    return new PromptBuildResult(
        new ProviderRequest("assembled", List.of()), null, 42, List.of(), null);
  }

  private static Session session() {
    return new Session(SESSION_ID, PROFILE, "cli", "u-1");
  }

  /** 期望结构化输出的 Profile（Agent 级默认 Schema，等价于 {@code AGENT.md} 的 {@code output_schema}）。 */
  private static Profile profile(int maxIterations) {
    return profileWithoutSchema(maxIterations)
        .withDefaultOutputSchema(QaSchemaCatalog.shared().resolve("qa.failure_triage.v1"));
  }

  private static Profile profileWithoutSchema(int maxIterations) {
    return new Profile(
        PROFILE,
        "测试 Agent",
        new Profile.Identity(PROFILE, "你是 QA 助手。"),
        new Profile.ProviderRef("stub", "stub-model", null),
        List.of("read_file"),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(maxIterations, null));
  }

  private static Profile repeatedFailureProfile() {
    return new Profile(
            PROFILE,
            "测试 Agent",
            new Profile.Identity(PROFILE, "你是 QA 助手。"),
            new Profile.ProviderRef("stub", "stub-model", null),
            List.of("read_file"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(5, null),
            Profile.ToolDiscoveryConfig.DISABLED,
            Profile.DelegationConfig.DISABLED,
            null,
            new Profile.RepeatedFailureConfig(true, 2))
        .withDefaultOutputSchema(QaSchemaCatalog.shared().resolve("qa.failure_triage.v1"));
  }

  private static ProviderResponse wants(ToolCallRequest... calls) {
    return new ProviderResponse(null, List.of(calls), null, FinishReason.TOOL_CALLS);
  }

  private static List<String> contents(Session session) {
    List<String> texts = new ArrayList<>();
    for (SessionMessage message : session.messages()) {
      texts.add(message.content() == null ? "" : message.content());
    }
    return texts;
  }

  private static ProviderResponse wantsTool() {
    return new ProviderResponse(
        null,
        List.of(new ToolCallRequest(TOOL_CALL_ID, "read_file", "{\"path\":\"build.log\"}")),
        null,
        FinishReason.TOOL_CALLS);
  }

  private static ProviderResponse reply(String content) {
    return new ProviderResponse(content, List.of(), null, FinishReason.STOP);
  }

  /** 只把 {@code LENGTH} 结尾的响应判为可续写的输出截断；其余一律视为正常完成。 */
  private static final class TruncationClassifier implements ProviderErrorClassifier {

    @Override
    public ClassifiedProviderFailure classifyFailure(
        String providerName, String providerType, Throwable error) {
      return null;
    }

    @Override
    public ClassifiedProviderFailure classifyResponse(
        String providerName,
        String providerType,
        ProviderResponse response,
        boolean observedToolCallDeltaInStream) {
      if (response == null || response.finishReason() != FinishReason.LENGTH) {
        return null;
      }
      return new ClassifiedProviderFailure(
          FailureCategory.OUTPUT_TRUNCATED,
          null,
          null,
          null,
          false,
          null,
          true,
          RecoveryReasonCode.PURE_TEXT_TRUNCATED,
          "输出被截断");
    }
  }

  /** 记录每次物理尝试的 {@code recovery_action}，并统计模型调用次数。 */
  private static final class ScriptedProvider implements ProviderService {

    private final List<ProviderResponse> script;
    private final List<String> actions = new ArrayList<>();
    private int calls;

    private ScriptedProvider(ProviderResponse... responses) {
      this.script = List.of(responses);
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      return next();
    }

    @Override
    public ProviderResponse chatStream(
        String sessionId,
        Profile profile,
        ProviderRequest request,
        com.qualityos.core.provider.StreamDeltaConsumer deltaConsumer,
        CancellationToken cancellationToken) {
      ProviderResponse response = next();
      if (deltaConsumer != null && response.content() != null && !response.content().isEmpty()) {
        deltaConsumer.onTextDelta(response.content(), false);
      }
      return response;
    }

    private ProviderResponse next() {
      actions.add(ProviderAttemptContext.currentOrDefault().recoveryAction().name());
      ProviderResponse response = script.get(Math.min(calls, script.size() - 1));
      calls++;
      return response;
    }

    private int calls() {
      return calls;
    }

    private List<String> actions() {
      return actions;
    }
  }

  /** 记录正文事件：用于断言「非法草稿没被当成交付物发出去」。 */
  private static final class RecordingSink implements RunEventSink {

    private final List<String> texts = new ArrayList<>();

    @Override
    public com.qualityos.core.run.RunEvent emit(RunEventType type, Map<String, Object> payload) {
      if (type == RunEventType.TEXT_DELTA && payload != null && payload.get("text") != null) {
        texts.add(payload.get("text").toString());
      }
      return new com.qualityos.core.run.RunEvent(
          "e-1", "r-q03", SESSION_ID, null, 1, type, Instant.EPOCH, payload);
    }

    private List<String> texts() {
      return texts;
    }
  }
}

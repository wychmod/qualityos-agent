package com.qualityos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.checkpoint.ResumePreflight;
import com.qualityos.core.checkpoint.RunCheckpointService;
import com.qualityos.core.interaction.InteractionPolicy;
import com.qualityos.core.interaction.InteractionService;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.run.RunSummaryReader;
import com.qualityos.core.schema.StructuredOutputValidationException;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.web.GlobalExceptionHandler;
import com.qualityos.web.security.SecurityProperties;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 068 / TC-Q03-04（REST）：同步入口 {@code POST /api/v1/runs} 的契约与「零模型调用」边界。
 *
 * <p>钉住四件事：
 *
 * <ol>
 *   <li>非法 Schema（未知名、外部 {@code $ref}）在任何受理与模型调用<b>之前</b>返回 400——断言的是「协调器一次都没受理、Agent 一次都没被调用」，这等价于
 *       {@code llm_calls} 增量为 0（写审计的代码根本没被走到）。
 *   <li>请求头与请求体作用域冲突返回 400，同样零受理。
 *   <li>合规输出以<b>解析后的 JSON 对象</b>出现在 {@code data.structuredOutput}（不是转义字符串）。
 *   <li>纠偏耗尽不抛 500：响应信封给出 {@code FAILED / STRUCTURED_OUTPUT_INVALID} 与字段路径清单。
 * </ol>
 *
 * <p>协调器按既有 Web 单测惯例用 mock：本用例验证的是 HTTP 契约与执行器装配，不是运行协调器的单终态语义（那由 {@code RunStopReasonTest} /
 * {@code RunCoordinatorTest} 覆盖）。
 */
class RunStructuredOutputApiTest {

  private static final String PROFILE = "qa-triage";
  private static final String RUN_ID = "run_q03_api";

  /** 与内置 {@code qa.quality_gate.v1} 对得上的合规样本。 */
  private static final String VALID_GATE =
      "{\"verdict\":\"PASS\",\"summary\":\"全部通过\",\"blockers\":[],\"metrics\":{\"passRate\":1.0},"
          + "\"evidenceRefs\":[\"junit.xml\"]}";

  private static final Principal ALICE =
      new Principal(
          "alice", PrincipalType.USER, Set.of("USER"), Set.of(), Set.of("*"), Set.of("*"));

  private final ObjectMapper mapper = new ObjectMapper();

  private SessionManager sessionManager;
  private ProfileRegistry profileRegistry;
  private AgentService agentService;
  private RunCoordinator coordinator;
  private RunContext runContext;
  private Session session;
  private PrincipalContext.Scope principalScope;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    sessionManager = mock(SessionManager.class);
    profileRegistry = mock(ProfileRegistry.class);
    agentService = mock(AgentService.class);
    coordinator = mock(RunCoordinator.class);

    when(profileRegistry.exists(PROFILE)).thenReturn(true);
    session = new Session("admin:console:" + PROFILE, PROFILE, "admin", "console");
    when(sessionManager.getOrCreate(anyString(), anyString(), anyString())).thenReturn(session);
    when(sessionManager.get(session.id())).thenReturn(Optional.of(session));
    // 只因 mock 无严格桩约束而提前备好；400 用例里协调器根本不会被触达。
    when(coordinator.waitingForSession(any())).thenReturn(Optional.empty());
    when(coordinator.accept(any())).thenReturn(RUN_ID);
    runContext =
        new RunContext(
            RUN_ID,
            null,
            session.id(),
            "web_sync",
            RunMode.NORMAL,
            Instant.parse("2026-12-28T00:10:00Z"),
            new CancellationToken(),
            (type, payload) -> null);
    when(coordinator.context(RUN_ID)).thenReturn(runContext);

    AgentCallExecutor callExecutor =
        new AgentCallExecutor(agentService, Runnable::run, Duration.ofSeconds(5), coordinator);
    RunApiController controller =
        new RunApiController(
            sessionManager,
            profileRegistry,
            agentService,
            coordinator,
            mock(RunEventBus.class),
            mock(RunAuditReader.class),
            mock(RunSummaryReader.class),
            new DefaultAccessAuthorizer(false),
            mock(InteractionService.class),
            mock(AsyncTaskExecutor.class),
            mapper,
            new SecurityProperties("enforced", List.of(), null, null),
            InteractionPolicy.defaults(),
            null,
            mock(RunCheckpointService.class),
            mock(ResumePreflight.class),
            callExecutor);
    mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    principalScope = PrincipalContext.open(ALICE);
  }

  @AfterEach
  void tearDown() {
    if (principalScope != null) {
      principalScope.close();
      principalScope = null;
    }
    PrincipalContext.clear();
  }

  @Test
  @DisplayName("TC-Q03-04：未知内置 Schema 名 → 400 且零受理、零模型调用")
  void unknownSchemaNameIsRejectedBeforeAnyRun() throws Exception {
    mvc.perform(
            post("/api/v1/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("{\"name\":\"qa.nope.v9\"}")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400))
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("qa.nope.v9")));

    assertNoRunAndNoModelCall();
  }

  @Test
  @DisplayName("TC-Q03-04：非法 Schema 名的错误消息已净化换行并截断，且零受理、零模型调用")
  void invalidSchemaNameMessageIsSanitizedAndBounded() throws Exception {
    String hugeName = "bad\\nname\\r" + "x".repeat(500);
    String body =
        "{\"profile\":\""
            + PROFILE
            + "\",\"message\":\"评估发布\",\"outputSchema\":{\"name\":\""
            + hugeName
            + "\",\"jsonSchema\":\"{\\\"type\\\":\\\"object\\\"}\"}}";
    String response =
        mvc.perform(post("/api/v1/runs").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400))
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    String message = mapper.readTree(response).get("message").asText();
    assertThat(message).doesNotContain("\n").doesNotContain("\r");
    assertThat(message.length()).isLessThan(300);
    assertThat(message).contains("bad_name_");
    assertNoRunAndNoModelCall();
  }

  @Test
  @DisplayName("TC-Q03-04：外部 $ref 的 Schema → 400 且零受理、零模型调用")
  void externalRefSchemaIsRejectedBeforeAnyRun() throws Exception {
    String externalRef =
        "{\"name\":\"custom\",\"jsonSchema\":"
            + "\"{\\\"$schema\\\":\\\"https://json-schema.org/draft/2020-12/schema\\\","
            + "\\\"$ref\\\":\\\"https://evil.example/schema.json\\\"}\"}";

    mvc.perform(
            post("/api/v1/runs").contentType(MediaType.APPLICATION_JSON).content(body(externalRef)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));

    assertNoRunAndNoModelCall();
  }

  @Test
  @DisplayName("TC-Q03-04：不消耗实例的 $ref 环 → 400 且零受理、零模型调用（不再等到终态才爆栈）")
  void cyclicRefSchemaIsRejectedBeforeAnyRun() throws Exception {
    // {"$ref":"#"} 语法 / 方言 / 元 Schema 全合法，但校验任意输出都会无限递归。
    // 修复前它通过受理、在终态校验时抛 StackOverflowError（同步入口 500、流式运行停在 ACCEPTED 等看门狗）。
    String body =
        "{\"profile\":\""
            + PROFILE
            + "\",\"message\":\"评估发布\",\"outputSchema\":{\"name\":\"custom\","
            + "\"jsonSchema\":\"{\\\"$schema\\\":\\\"https://json-schema.org/draft/2020-12/schema\\\","
            + "\\\"$ref\\\":\\\"#\\\"}\"}}";

    mvc.perform(post("/api/v1/runs").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400))
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("引用环")));

    assertNoRunAndNoModelCall();
  }

  @Test
  @DisplayName("TC-Q03-04：请求头与请求体作用域冲突 → 400，Schema 合法也不进入受理")
  void headerBodyScopeConflictIsRejectedBeforeAnyRun() throws Exception {
    mvc.perform(
            post("/api/v1/runs")
                .header("X-Project-Id", "payment")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"profile\":\""
                        + PROFILE
                        + "\",\"message\":\"评估发布\",\"projectId\":\"order\",\"env\":\"fat\","
                        + "\"outputSchema\":{\"name\":\"qa.quality_gate.v1\"}}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(400));

    assertNoRunAndNoModelCall();
  }

  @Test
  @DisplayName("结构化输出以 JSON 对象出现在 data.structuredOutput（不是转义字符串）")
  void completedRunReturnsParsedStructuredOutput() throws Exception {
    when(agentService.process(any(Session.class), any()))
        .thenAnswer(
            invocation -> {
              RunContext.current().structuredOutput(mapper.readTree(VALID_GATE));
              return VALID_GATE;
            });

    String response =
        mvc.perform(
                post("/api/v1/runs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"profile\":\""
                            + PROFILE
                            + "\",\"message\":\"评估发布\","
                            + "\"outputSchema\":{\"name\":\"qa.quality_gate.v1\"}}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.status").value("COMPLETED"))
            .andExpect(jsonPath("$.data.runId").value(RUN_ID))
            .andExpect(jsonPath("$.data.reply").value(VALID_GATE))
            // 关键断言：结构化输出是对象，消费方可以直接 $.data.structuredOutput.verdict 取值。
            .andExpect(jsonPath("$.data.structuredOutput.verdict").value("PASS"))
            .andExpect(jsonPath("$.data.structuredOutput.evidenceRefs[0]").value("junit.xml"))
            // 成功时不出现错误明细键。
            .andExpect(jsonPath("$.data.errorDetail").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    assertThat(response).contains("\"structuredOutput\":{");
  }

  @Test
  @DisplayName("纠偏耗尽 → 200 信封给出 FAILED / STRUCTURED_OUTPUT_INVALID 与字段路径，不抛 500")
  void exhaustedRepairReturnsFailedEnvelopeInsteadOf500() throws Exception {
    when(agentService.process(any(Session.class), any()))
        .thenThrow(
            new StructuredOutputValidationException(
                List.of("$.verdict: 必须是 PASS/WARN/BLOCK 之一", "$.blockers: 必须存在")));

    mvc.perform(
            post("/api/v1/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"profile\":\""
                        + PROFILE
                        + "\",\"message\":\"评估发布\","
                        + "\"outputSchema\":{\"name\":\"qa.quality_gate.v1\"}}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.status").value("FAILED"))
        .andExpect(jsonPath("$.data.terminalReason").value("STRUCTURED_OUTPUT_INVALID"))
        .andExpect(jsonPath("$.data.reply").doesNotExist())
        .andExpect(jsonPath("$.data.structuredOutput").doesNotExist())
        .andExpect(jsonPath("$.data.errorDetail[0]").value("$.verdict: 必须是 PASS/WARN/BLOCK 之一"))
        .andExpect(jsonPath("$.data.errorDetail[1]").value("$.blockers: 必须存在"));
  }

  /** 未声明 Schema 的请求不追加 structuredOutput 键，保持既有同步响应形状。 */
  @Test
  @DisplayName("回归：未声明 Schema 时响应不含 structuredOutput 键")
  void runWithoutSchemaKeepsLegacyReplyShape() throws Exception {
    when(agentService.process(any(Session.class), any())).thenReturn("自由文本答复");

    mvc.perform(
            post("/api/v1/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"" + PROFILE + "\",\"message\":\"你好\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("COMPLETED"))
        .andExpect(jsonPath("$.data.reply").value("自由文本答复"))
        .andExpect(jsonPath("$.data.structuredOutput").doesNotExist());
  }

  private void assertNoRunAndNoModelCall() {
    verify(coordinator, never()).accept(any());
    verifyNoInteractions(agentService);
  }

  private static String body(String outputSchema) {
    return "{\"profile\":\""
        + PROFILE
        + "\",\"message\":\"评估发布\",\"outputSchema\":"
        + outputSchema
        + "}";
  }
}

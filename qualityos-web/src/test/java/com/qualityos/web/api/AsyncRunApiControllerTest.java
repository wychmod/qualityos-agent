package com.qualityos.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.agent.AgentService;
import com.qualityos.core.artifact.ArtifactConflictException;
import com.qualityos.core.interaction.InteractionPolicy;
import com.qualityos.core.interaction.InteractionService;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.run.AsyncRunRequest;
import com.qualityos.core.run.AsyncRunService;
import com.qualityos.core.run.AsyncRunSubmitResult;
import com.qualityos.core.run.RunAuditReader;
import com.qualityos.core.run.RunCoordinator;
import com.qualityos.core.run.RunEventBus;
import com.qualityos.core.run.RunStatus;
import com.qualityos.core.run.RunSummaryReader;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.webhook.WebhookUrlValidator;
import com.qualityos.web.GlobalExceptionHandler;
import com.qualityos.web.security.SecurityProperties;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * PRD-Q05：{@code POST /api/v1/runs/async} 的 HTTP 契约回归。
 *
 * <p>重点钉住三处评审缺陷：缺 {@code Idempotency-Key} 必须在作用域 / 回调校验之前 400；幂等键必须 1–128 位 ASCII； 幂等摘要必须覆盖 {@code
 * callbackHeaders} 与 {@code outputSchema}（同键改这两项应得到不同摘要 → 409）。
 */
class AsyncRunApiControllerTest {

  private static final String PROFILE = "qa";
  private static final Principal ALICE =
      new Principal(
          "alice", PrincipalType.USER, Set.of("USER"), Set.of(), Set.of("*"), Set.of("*"));

  private final ObjectMapper mapper = new ObjectMapper();

  private AsyncRunService asyncRunService;
  private WebhookUrlValidator validator;
  private MockMvc mvc;
  private PrincipalContext.Scope principalScope;

  @BeforeEach
  void setUp() {
    SessionManager sessionManager = mock(SessionManager.class);
    ProfileRegistry profileRegistry = mock(ProfileRegistry.class);
    asyncRunService = mock(AsyncRunService.class);
    validator = url -> {};

    when(profileRegistry.exists(PROFILE)).thenReturn(true);
    Session session = new Session("admin:console:" + PROFILE, PROFILE, "web", null);
    when(sessionManager.getOrCreate(anyString(), anyString(), anyString())).thenReturn(session);
    when(asyncRunService.submit(any(), any(), anyString(), any()))
        .thenReturn(
            new AsyncRunSubmitResult("run_async_1", RunStatus.ACCEPTED, "default", "local", false));

    RunApiController controller =
        new RunApiController(
            sessionManager,
            profileRegistry,
            mock(AgentService.class),
            mock(RunCoordinator.class),
            mock(RunEventBus.class),
            mock(RunAuditReader.class),
            mock(RunSummaryReader.class),
            new DefaultAccessAuthorizer(false),
            mock(InteractionService.class),
            mock(AsyncTaskExecutor.class),
            mapper,
            new SecurityProperties("unauthenticated-local", List.of(), null, null),
            InteractionPolicy.defaults(),
            null,
            null,
            null,
            null,
            null,
            asyncRunService,
            validator);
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
    }
    PrincipalContext.clear();
  }

  @Test
  @DisplayName("缺 Idempotency-Key 在作用域冲突 / 回调校验之前返回 400")
  void missingIdempotencyKeyWinsOverScopeAndCallbackValidation() throws Exception {
    String body =
        "{\"profile\":\"qa\",\"message\":\"hi\",\"callbackUrl\":\"http://127.0.0.1:9/hook\","
            + "\"projectId\":\"proj-b\",\"env\":\"fat\"}";

    mvc.perform(
            post("/api/v1/runs/async")
                .header("X-Project-Id", "proj-a")
                .header("X-Env", "fat")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isBadRequest())
        .andExpect(
            jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Idempotency-Key")));
  }

  @Test
  @DisplayName("Idempotency-Key 必须是 1–128 位 ASCII：非 ASCII / 超长都 400")
  void idempotencyKeyMustBeAsciiAndBounded() throws Exception {
    String body = "{\"profile\":\"qa\",\"message\":\"hi\"}";

    mvc.perform(
            post("/api/v1/runs/async")
                .header("Idempotency-Key", "键-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("ASCII")));

    mvc.perform(
            post("/api/v1/runs/async")
                .header("Idempotency-Key", "k".repeat(129))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("128")));
  }

  @Test
  @DisplayName("callbackHeaders 含 JSON null 时返回 400 而不是 500")
  void nullCallbackHeaderValueIsRejectedAsBadRequest() throws Exception {
    String body =
        "{\"profile\":\"qa\",\"message\":\"hi\","
            + "\"callbackUrl\":\"http://127.0.0.1:9/hook\","
            + "\"callbackHeaders\":{\"X-Callback-Trace\":null}}";

    mvc.perform(
            post("/api/v1/runs/async")
                .header("Idempotency-Key", "key-null-header")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isBadRequest())
        .andExpect(
            jsonPath("$.message").value(org.hamcrest.Matchers.containsString("callbackHeaders")));
  }

  @Test
  @DisplayName("幂等摘要包含 callbackHeaders 与 outputSchema：改任一项摘要都变化，等价声明摘要一致")
  void requestHashCoversCallbackHeadersAndOutputSchema() throws Exception {
    String base =
        "{\"profile\":\"qa\",\"message\":\"hi\"," + "\"callbackUrl\":\"http://127.0.0.1:9/hook\",";

    String hashHeadersA =
        submitAndCaptureHash(base + "\"callbackHeaders\":{\"X-Callback-A\":\"1\"}}", "key-hash");
    clearInvocations(asyncRunService);
    String hashHeadersB =
        submitAndCaptureHash(base + "\"callbackHeaders\":{\"X-Callback-A\":\"2\"}}", "key-hash");
    clearInvocations(asyncRunService);
    String hashHeadersReordered =
        submitAndCaptureHash(
            base + "\"callbackHeaders\":{\"X-Callback-B\":\"2\",\"X-Callback-A\":\"1\"}}",
            "key-hash");
    clearInvocations(asyncRunService);
    String hashHeadersReorderedAgain =
        submitAndCaptureHash(
            base + "\"callbackHeaders\":{\"X-Callback-A\":\"1\",\"X-Callback-B\":\"2\"}}",
            "key-hash");
    clearInvocations(asyncRunService);
    String hashNoSchema =
        submitAndCaptureHash(base + "\"callbackHeaders\":{\"X-Callback-A\":\"1\"}}", "key-hash");
    clearInvocations(asyncRunService);
    String hashWithSchema =
        submitAndCaptureHash(
            base
                + "\"callbackHeaders\":{\"X-Callback-A\":\"1\"},"
                + "\"outputSchema\":{\"name\":\"qa.quality_gate.v1\"}}",
            "key-hash");
    clearInvocations(asyncRunService);
    String hashWithSchemaSame =
        submitAndCaptureHash(
            base
                + "\"callbackHeaders\":{\"X-Callback-A\":\"1\"},"
                + "\"outputSchema\":{\"name\":\"qa.quality_gate.v1\"}}",
            "key-hash");
    clearInvocations(asyncRunService);
    String hashWithDifferentSchema =
        submitAndCaptureHash(
            base
                + "\"callbackHeaders\":{\"X-Callback-A\":\"1\"},"
                + "\"outputSchema\":{\"name\":\"qa.test_plan.v1\"}}",
            "key-hash");

    assertThat(hashHeadersA).isNotEqualTo(hashHeadersB);
    assertThat(hashHeadersReordered).isEqualTo(hashHeadersReorderedAgain);
    assertThat(hashWithSchema).isNotEqualTo(hashNoSchema);
    assertThat(hashWithSchemaSame).isEqualTo(hashWithSchema);
    assertThat(hashWithDifferentSchema).isNotEqualTo(hashWithSchema);
  }

  @Test
  @DisplayName("新受理返回 202 + Location + X-Run-Id；幂等重放返回 200")
  void acceptedAndReplayedStatusCodes() throws Exception {
    String body = "{\"profile\":\"qa\",\"message\":\"hi\"}";

    mvc.perform(
            post("/api/v1/runs/async")
                .header("Idempotency-Key", "key-new")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isAccepted())
        .andExpect(header().string("X-Run-Id", "run_async_1"))
        .andExpect(header().string("Location", "/api/v1/runs/run_async_1"))
        .andExpect(jsonPath("$.data.replayed").value(false));

    when(asyncRunService.submit(any(), any(), anyString(), any()))
        .thenReturn(
            new AsyncRunSubmitResult("run_async_1", RunStatus.RUNNING, "default", "local", true));
    mvc.perform(
            post("/api/v1/runs/async")
                .header("Idempotency-Key", "key-new")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.replayed").value(true))
        .andExpect(jsonPath("$.data.status").value("RUNNING"));
  }

  @Test
  @DisplayName("同键不同摘要的领域冲突映射 409")
  void idempotencyConflictMapsTo409() throws Exception {
    when(asyncRunService.submit(any(), any(), anyString(), any()))
        .thenThrow(new ArtifactConflictException("同一 Idempotency-Key 不能改选请求内容"));

    mvc.perform(
            post("/api/v1/runs/async")
                .header("Idempotency-Key", "key-conflict")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"qa\",\"message\":\"hi\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(409));
  }

  private String submitAndCaptureHash(String body, String key) throws Exception {
    mvc.perform(
            post("/api/v1/runs/async")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isAccepted());
    ArgumentCaptor<AsyncRunRequest> captor = ArgumentCaptor.forClass(AsyncRunRequest.class);
    verify(asyncRunService, times(1)).submit(any(), captor.capture(), anyString(), any());
    assertThat(captor.getValue().idempotencyKey()).isEqualTo(key);
    return captor.getValue().requestHash();
  }
}

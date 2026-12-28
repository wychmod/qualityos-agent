package com.qualityos.web.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.core.sandbox.SandboxWhitelistAdmin;
import com.qualityos.core.sandbox.WhitelistEntry;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.SessionVisibility;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionManager;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.tool.ToolRegistry;
import com.qualityos.web.GlobalExceptionHandler;
import com.qualityos.web.api.SessionApiController;
import com.qualityos.web.api.ToolApiController;
import com.qualityos.web.project.ProjectContextFilter;
import com.qualityos.web.project.ProjectScopeProperties;
import com.qualityos.web.sandbox.SandboxWhitelistController;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * TC-Q02-05：面向真实业务与管理控制器（SessionApiController、SandboxWhitelistController、ToolApiController）的
 * 项目/环境鉴权与隔离门禁验证：越权 403（零下游调用）、请求头与请求体冲突 400、跨项目读 403、空授权与网关 HMAC 强制模式 fail-closed、
 * 白名单匿名/非管理员/跨项目写拦截、/api/v1/tools 跨项目 MCP 过滤。
 */
class ProjectAuthorizationGateTest {

  private static final String ORDER_TOKEN = "tok-order-fat-secret";
  private static final String ORDER_ADMIN_TOKEN = "tok-order-admin-secret";
  private static final String EMPTY_GRANT_TOKEN = "tok-empty-grant-secret";
  private static final String GATEWAY_SECRET = "gw-hmac-shared-secret";

  @Test
  @DisplayName(
      "TC-Q02-05：真实业务/管理端点全链路验证（403 零下游调用、400 头体冲突、跨项目读拦截、白名单鉴权、工具列表过滤、Gateway fail-closed）")
  void realControllersEnforceProjectAuthorizationAndIsolation() throws Exception {
    SecurityProperties security =
        new SecurityProperties(
            "enforced",
            List.of(
                new SecurityProperties.Token(
                    "qa-order",
                    ORDER_TOKEN,
                    "USER",
                    List.of("USER"),
                    List.of(),
                    List.of("order"),
                    List.of("fat")),
                new SecurityProperties.Token(
                    "admin-order",
                    ORDER_ADMIN_TOKEN,
                    "ADMIN",
                    List.of("ADMIN"),
                    List.of(),
                    List.of("order"),
                    List.of("fat")),
                new SecurityProperties.Token(
                    "empty-user",
                    EMPTY_GRANT_TOKEN,
                    "USER",
                    List.of("USER"),
                    List.of(),
                    List.of(),
                    List.of())),
            new SecurityProperties.Gateway(GATEWAY_SECRET, 300),
            null);
    ProjectScopeProperties projectProps = new ProjectScopeProperties(true, "default", "local");
    ObjectMapper mapper = new ObjectMapper();
    WebAuthenticationResolver resolver = new WebAuthenticationResolver(security, true);
    DefaultAccessAuthorizer authorizer = new DefaultAccessAuthorizer(false);

    // 1. 真实 SessionApiController + 记录调用次数的 AgentCallExecutor / SessionManager
    Profile qaProfile =
        new Profile(
            "qa-bot",
            "QA",
            new Profile.Identity("QA", "test"),
            new Profile.ProviderRef("mock", "mock-m", 0.0),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            new Profile.Settings(5, 10));
    ProfileRegistry profileRegistry = new ProfileRegistry();
    profileRegistry.register(qaProfile);

    Session orderSession =
        Session.rehydrate(
            "web:qa-order:qa-bot:order-1",
            "qa-bot",
            "web",
            "qa-order",
            "active",
            Instant.now(),
            Instant.now(),
            List.of(),
            "qa-order",
            SessionVisibility.PROTECTED,
            1L,
            "order",
            "fat");
    Session paymentSession =
        Session.rehydrate(
            "web:qa-order:qa-bot:pay-1",
            "qa-bot",
            "web",
            "qa-order",
            "active",
            Instant.now(),
            Instant.now(),
            List.of(),
            "qa-order",
            SessionVisibility.PROTECTED,
            1L,
            "payment",
            "fat");

    AtomicInteger sessionCreateCalls = new AtomicInteger();
    SessionManager sessionManager = Mockito.mock(SessionManager.class);
    Mockito.when(
            sessionManager.openOwned(
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.anyString(),
                Mockito.any()))
        .thenAnswer(
            inv -> {
              sessionCreateCalls.incrementAndGet();
              return orderSession;
            });
    Mockito.when(sessionManager.get(orderSession.id())).thenReturn(Optional.of(orderSession));
    Mockito.when(sessionManager.get(paymentSession.id())).thenReturn(Optional.of(paymentSession));

    SessionApiController sessionController =
        new SessionApiController(sessionManager, profileRegistry, null, authorizer, security);

    // 2. 真实 SandboxWhitelistController
    SandboxWhitelistAdmin whitelistAdmin = Mockito.mock(SandboxWhitelistAdmin.class);
    Mockito.when(whitelistAdmin.add(Mockito.any()))
        .thenAnswer(
            inv -> {
              var cmd = (com.qualityos.core.sandbox.WhitelistCommand) inv.getArgument(0);
              return new WhitelistEntry(
                  1L,
                  cmd.type(),
                  cmd.value(),
                  cmd.description(),
                  Instant.now(),
                  Instant.now(),
                  cmd.projectId(),
                  cmd.env());
            });
    SandboxWhitelistController whitelistController =
        new SandboxWhitelistController(whitelistAdmin, authorizer, security);

    // 3. 真实 ToolApiController（注册一个 payment/fat MCP 工具和一个全局共享 MCP 工具）
    ToolRegistry toolRegistry = new ToolRegistry();
    toolRegistry.registerMcpTools("pay-mcp", List.of(stubTool("pay_charge")), "payment", "fat");
    toolRegistry.registerMcpTools("shared-mcp", List.of(stubTool("shared_ping")), "*", "*");
    ToolApiController toolController = new ToolApiController(toolRegistry, authorizer, security);

    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(sessionController, whitelistController, toolController)
            .setControllerAdvice(new GlobalExceptionHandler())
            .addFilters(
                new AuthenticationFilter(resolver, mapper),
                new ProjectContextFilter(projectProps, security, mapper))
            .build();

    // A. 合法范围 (order, fat) 建会话 -> 200
    mvc.perform(
            post("/api/v1/sessions")
                .header("Authorization", "Bearer " + ORDER_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"qa-bot\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.id").value(orderSession.id()));
    assertThat(sessionCreateCalls.get()).isEqualTo(1);

    // B. 越权项目 (payment, fat) 与越权环境 (order, uat) -> 403，且 0 次业务/模型调用
    mvc.perform(
            post("/api/v1/sessions")
                .header("Authorization", "Bearer " + ORDER_TOKEN)
                .header("X-Project-Id", "payment")
                .header("X-Env", "fat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"qa-bot\"}"))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/v1/sessions/" + orderSession.id() + "/messages")
                .header("Authorization", "Bearer " + ORDER_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "uat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"hi\"}"))
        .andExpect(status().isForbidden());
    assertThat(sessionCreateCalls.get()).isEqualTo(1);

    // C. Header 与 Body 作用域冲突 -> 400（零下游调用）
    mvc.perform(
            post("/api/v1/sessions")
                .header("Authorization", "Bearer " + ORDER_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"qa-bot\",\"projectId\":\"payment\",\"env\":\"fat\"}"))
        .andExpect(status().isBadRequest());
    assertThat(sessionCreateCalls.get()).isEqualTo(1);

    // D. 携带合法 (order, fat) 头越权读取 payment/fat 的会话对象 -> 403（对象级隔离）
    mvc.perform(
            get("/api/v1/sessions/" + paymentSession.id())
                .header("Authorization", "Bearer " + ORDER_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat"))
        .andExpect(status().isForbidden());

    // E. 空授权列表在 enforce-explicit=true 下默认 deny-all -> 403
    mvc.perform(
            get("/api/v1/tools")
                .header("Authorization", "Bearer " + EMPTY_GRANT_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat"))
        .andExpect(status().isForbidden());

    // F. Gateway HMAC 在 enforce-explicit=true 下默认 fail-closed -> 403
    String ts = String.valueOf(Instant.now().getEpochSecond());
    String sig = hmacHex(GATEWAY_SECRET, "gw-user\nUSER\n" + ts);
    mvc.perform(
            get("/api/v1/tools")
                .header(WebAuthenticationResolver.PRINCIPAL, "gw-user")
                .header(WebAuthenticationResolver.ROLES, "USER")
                .header(WebAuthenticationResolver.TIMESTAMP, ts)
                .header(WebAuthenticationResolver.SIGNATURE, sig)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat"))
        .andExpect(status().isForbidden());

    // G. 非法字符与强制模式缺参 -> 400
    mvc.perform(
            get("/api/v1/tools")
                .header("Authorization", "Bearer " + ORDER_TOKEN)
                .header("X-Project-Id", "../etc")
                .header("X-Env", "fat"))
        .andExpect(status().isBadRequest());
    mvc.perform(get("/api/v1/tools").header("Authorization", "Bearer " + ORDER_TOKEN))
        .andExpect(status().isBadRequest());

    // H. /api/v1/tools 仅返回当前作用域可用工具（排除 payment/fat 的 pay_charge）
    mvc.perform(
            get("/api/v1/tools")
                .header("Authorization", "Bearer " + ORDER_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].name").value("shared_ping"));

    // I. SandboxWhitelistController：匿名 -> 401；普通用户 -> 403；项目管理员写 */* 全局基线 -> 403；写本作用域 (order, fat)
    // -> 201
    mvc.perform(
            get("/api/v1/sandbox/whitelist").header("X-Project-Id", "order").header("X-Env", "fat"))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            get("/api/v1/sandbox/whitelist")
                .header("Authorization", "Bearer " + ORDER_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat"))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/v1/sandbox/whitelist")
                .header("Authorization", "Bearer " + ORDER_ADMIN_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"type\":\"HTTP_DOMAIN\",\"value\":\"evil.com\",\"projectId\":\"*\",\"env\":\"*\"}"))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/v1/sandbox/whitelist")
                .header("Authorization", "Bearer " + ORDER_ADMIN_TOKEN)
                .header("X-Project-Id", "order")
                .header("X-Env", "fat")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"HTTP_DOMAIN\",\"value\":\"fat.order.local\"}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.data.projectId").value("order"))
        .andExpect(jsonPath("$.data.env").value("fat"));
  }

  private static QualityTool stubTool(String name) {
    return new QualityTool() {
      @Override
      public String getName() {
        return name;
      }

      @Override
      public String getDescription() {
        return name;
      }

      @Override
      public String getInputSchema() {
        return "{\"type\":\"object\",\"properties\":{}}";
      }

      @Override
      public ToolResult execute(JsonNode input) {
        return ToolResult.success("ok");
      }
    };
  }

  private static String hmacHex(String secret, String canonical) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    byte[] raw = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
    StringBuilder builder = new StringBuilder(raw.length * 2);
    for (byte value : raw) {
      builder.append(Character.forDigit((value >> 4) & 0xF, 16));
      builder.append(Character.forDigit(value & 0xF, 16));
    }
    return builder.toString();
  }
}

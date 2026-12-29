package com.qualityos.boot.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.media.ImagePart;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.prompt.BudgetExceededException;
import com.qualityos.core.prompt.CalibratingTokenEstimator;
import com.qualityos.core.prompt.ContextBudgetPolicy;
import com.qualityos.core.prompt.PromptBuildResult;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.ChatMessage;
import com.qualityos.core.provider.ModelCapabilityViolationException;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.session.Session;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.provider.ProvidersProperties;
import com.qualityos.provider.SpringAiMessageMapper;
import com.qualityos.provider.SpringAiProviderServiceImpl;
import com.qualityos.provider.ToolSchemaAdapter;
import com.qualityos.storage.JpaSessionManager;
import com.qualityos.storage.SessionRepository;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * PRD-Q04 / TC-Q04-01、TC-Q04-02、TC-Q04-05。
 *
 * <ul>
 *   <li><b>TC-Q04-01</b>：{@code supportsVision=false} 的模型收到含图请求 → 4 参 {@link
 *       ModelCapabilityViolationException}{@code (provider, model, "VISION_NOT_SUPPORTED",
 *       ...)}，上游调用次数为 0。
 *   <li><b>TC-Q04-02</b>：真实最小 PNG 经 {@link MediaStore} 落库后，<b>同步</b> {@link SpringAiMessageMapper}
 *       与 OpenAI <b>流式</b> wire 体都带图片，而 {@code sessions.messages_json} 只有 {@code mediaId}、零 Base64。
 *   <li><b>TC-Q04-05</b>：多轮带图历史触发预算收缩——较早轮次的图降级为文本占位且不拆散 {@code HistoryUnit}，当前轮图保留； 必需段 + 当前图超窗口 →
 *       {@code CONTEXT_BUDGET_EXCEEDED}。
 * </ul>
 *
 * <p>用真 SQLite（V1–V27 全量迁移）与本地 {@link HttpServer} 协议桩：断言的是「上游实际收到的 JSON」与「库里实际写下的 JSON」，不是 mock
 * 的调用参数。
 */
@SpringBootTest(classes = q04support.Q04MediaTestApplication.class)
class MultimodalVisionRuntimeTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String DB_URL = "jdbc:sqlite:" + tempDb("qualityos-q04-vision-");

  /** 本类不需要任何工具：空目录让 Profile 的可见工具集恒为空。 */
  private static final ToolCatalog EMPTY_CATALOG =
      new ToolCatalog() {
        @Override
        public List<QualityTool> toolsFor(Profile profile) {
          return List.of();
        }

        @Override
        public QualityTool find(String name) {
          return null;
        }
      };

  private static final byte[] PNG =
      concat(
          new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A},
          "q04-minimal-png".getBytes(StandardCharsets.US_ASCII));

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    // 媒体字节必须落在临时工作区：默认 .qualityos 是相对 CWD 的，会让测试把图片写进仓库。
    registry.add("workspace.root", () -> WORKSPACE.toString());
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  private static final Path WORKSPACE = tempWorkspace();

  @Autowired private MediaStore mediaStore;
  @Autowired private DataSource dataSource;
  @Autowired private SessionRepository sessionRepository;

  private HttpServer server;
  private final AtomicInteger upstreamCalls = new AtomicInteger();
  private volatile JsonNode lastWireBody;

  @BeforeEach
  void startServer() throws IOException {
    upstreamCalls.set(0);
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/chat/completions",
        exchange -> {
          JsonNode body = MAPPER.readTree(readBody(exchange));
          lastWireBody = body;
          upstreamCalls.incrementAndGet();
          byte[] response = finalBody().getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  @DisplayName("TC-Q04-01：supportsVision=false → 4 参 VISION_NOT_SUPPORTED，上游 0 次调用")
  void nonVisionModelRejectsBeforeAnyUpstreamCall() {
    SpringAiProviderServiceImpl service = service("openai", "deepseek-chat");
    ProviderRequest request = imageRequest("med_0123456789abcdef");

    assertThatThrownBy(() -> service.chat("s-q0401", profile("openai", "deepseek-chat"), request))
        .isInstanceOf(ModelCapabilityViolationException.class)
        .satisfies(
            error -> {
              ModelCapabilityViolationException violation =
                  (ModelCapabilityViolationException) error;
              assertThat(violation.requiredCapability()).isEqualTo("VISION_NOT_SUPPORTED");
              assertThat(violation.providerName()).isEqualTo("openai");
              assertThat(violation.modelName()).isEqualTo("deepseek-chat");
              assertThat(violation.getMessage()).contains("不支持图片输入");
            });

    // 上游 0 次调用：协议桩一次都没被打到。
    assertThat(upstreamCalls.get()).isZero();
  }

  @Test
  @DisplayName("TC-Q04-01：supportsVision=true 的视觉模型放行（gpt-4o 内置基线）")
  void visionModelIsAllowed() {
    SpringAiProviderServiceImpl service = service("openai", "gpt-4o");

    ProviderResponse response =
        service.chat(
            "s-q0401-ok", profile("openai", "gpt-4o"), imageRequest("med_0123456789abcdef"));

    assertThat(response).isNotNull();
    assertThat(upstreamCalls.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("TC-Q04-02：同步 mapper 与 OpenAI 流式 wire 都带图片，库中只有 mediaId、零 Base64")
  void visionRoundTripKeepsBase64OutOfDatabase() throws Exception {
    String mediaId = savePng();
    String base64 = java.util.Base64.getEncoder().encodeToString(PNG);

    // ① 同步路径：SpringAiMessageMapper 把 ImagePart 翻译成 Spring AI Media。
    SpringAiMessageMapper mapper = new SpringAiMessageMapper(mediaStore);
    List<Message> messages = mapper.toSpringAiMessages(imageRequest(mediaId));
    UserMessage user =
        messages.stream()
            .filter(UserMessage.class::isInstance)
            .map(UserMessage.class::cast)
            .findFirst()
            .orElseThrow();
    assertThat(user.getMedia()).hasSize(1);
    assertThat(user.getMedia().get(0).getMimeType().toString()).isEqualTo("image/png");
    assertThat(user.getMedia().get(0).getDataAsByteArray()).isEqualTo(PNG);

    // ② 流式路径：OpenAI wire JSON 的 content 是 [text, image_url(data URI)]。
    SpringAiProviderServiceImpl service = service("openai", "gpt-4o");
    service.chatStream(
        "s-q0402-stream",
        profile("openai", "gpt-4o"),
        imageRequest(mediaId),
        (piece, first) -> {},
        null);
    JsonNode wireMessages = lastWireBody.path("messages");
    JsonNode userNode =
        java.util.stream.StreamSupport.stream(wireMessages.spliterator(), false)
            .filter(node -> "user".equals(node.path("role").asText()))
            .findFirst()
            .orElseThrow();
    JsonNode content = userNode.path("content");
    assertThat(content.isArray()).isTrue();
    String serialized = content.toString();
    assertThat(serialized).contains("\"type\":\"image_url\"");
    assertThat(serialized).contains("data:image/png;base64," + base64);

    // ③ 数据库：会话与审计 JSON 里只有 mediaId，没有任何 Base64。
    Session session = new Session("s-q0402", "vision-agent", "web", "alice");
    session.appendUserMessage("看这张截图", List.of(storedImagePart(mediaId)));
    String inMemory = serializeMessages(session);
    assertThat(inMemory).contains(mediaId).doesNotContain(base64);

    // 真实落库：经 JpaSessionManager 写入 sessions.messages_json 后直接从 SQLite 读回断言。
    JpaSessionManager sessionManager = new JpaSessionManager(sessionRepository);
    sessionManager.save(session);
    String persisted = readPersistedMessages(session.id());
    assertThat(persisted).contains(mediaId);
    assertThat(persisted).doesNotContain(base64);
    assertThat(persisted).doesNotContain("data:image/png;base64,");
    assertThat(persisted.length()).as("会话 JSON 必须是轻量元数据而不是 MB 级 Base64").isLessThan(4096);
  }

  @Test
  @DisplayName("TC-Q04-05：较早轮次图降级为占位、不拆 HistoryUnit，当前轮图保留")
  void olderTurnImagesDegradeWithoutSplittingHistoryUnits() {
    String olderId = "med_00000000000000aa";
    String newerId = "med_00000000000000bb";
    String currentId = "med_00000000000000cc";
    Session session = new Session("s-q0405", "vision-agent", "web", "alice");
    // 第 1 轮（旧）：用户带图 + 助手发起工具 + 工具结果（一个不可拆的 TOOL_PAIR_GROUP）。
    session.appendUserMessage("第一张图", List.of(imagePart(olderId)));
    session.appendAssistantMessage(
        new ProviderResponse(
            null,
            List.of(
                new com.qualityos.core.provider.ToolCallRequest(
                    "call-old", "read_file", "{\"path\":\"a.txt\"}")),
            null,
            com.qualityos.core.provider.FinishReason.TOOL_CALLS));
    session.appendToolResult(
        "call-old", "read_file", com.qualityos.core.tool.ToolResult.success("A"));
    // 第 2 轮：用户带图 + 纯文本答复。
    session.appendUserMessage("第二张图", List.of(imagePart(newerId)));
    session.appendAssistantMessage(
        new ProviderResponse("好的", List.of(), null, com.qualityos.core.provider.FinishReason.STOP));
    // 第 3 轮：用户带图（当前轮），必须保留。
    session.appendUserMessage("当前这张图", List.of(imagePart(currentId)));

    // 只看最近 1 个历史带图轮次：第 2 轮原图保留，第 1 轮降级（当前轮永远保留，见 buildWithBudget 的 mandatory 段）。
    PromptBuilder builder = promptBuilder(1);
    PromptBuildResult built = builder.buildWithBudget(session, visionProfile());

    String allContent =
        built.request().messages().stream()
            .map(ChatMessage::content)
            .reduce("", (left, right) -> left + "\n" + right);
    assertThat(allContent)
        .as("较早轮次的图降级为文本占位（仍带 mediaId，可追溯）")
        .contains("[image omitted: mediaId=" + olderId + "]");
    // 当前轮仍保留原图（结构化消息里带 ImagePart）。
    boolean currentImageKept =
        built.request().messages().stream()
            .flatMap(message -> message.parts().stream())
            .anyMatch(part -> part instanceof ImagePart image && image.mediaId().equals(currentId));
    assertThat(currentImageKept).as("当前轮图片必须保留原图").isTrue();
    // 不拆散工具配对：ASSISTANT(toolCalls) 与紧随其后的 TOOL_RESULT 成对出现。
    assertPairingIntact(built.request().messages());
  }

  @Test
  @DisplayName("TC-Q04-05：必需段 + 当前图超窗口 → CONTEXT_BUDGET_EXCEEDED，且零上游调用")
  void currentImagesExceedingWindowFailFast() {
    String currentId = "med_00000000000000cc";
    Session session = new Session("s-q0405-over", "vision-agent", "web", "alice");
    session.appendUserMessage("超小窗口下的当前图", List.of(imagePart(currentId)));

    // 极小窗口：必需段 + 当前轮 512 token 图必然装不下。
    PromptBuilder builder = promptBuilderWithWindow(500);

    assertThatThrownBy(() -> builder.buildWithBudget(session, visionProfile()))
        .isInstanceOf(BudgetExceededException.class)
        .satisfies(
            error ->
                assertThat(((BudgetExceededException) error).breakdown().overflowTokens())
                    .isGreaterThan(0));
    assertThat(upstreamCalls.get()).isZero();
  }

  @Test
  @DisplayName("TC-Q04-05：较早工具截图的附件降级为占位、不拆 HistoryUnit，且不残留 ImagePart")
  void olderToolAttachmentDegradesWithoutBreakingPairing() {
    String mediaId = savePng();
    com.qualityos.core.media.MediaAttachment attachment = mediaStore.find(mediaId).orElseThrow();
    Session session = new Session("s-q0405-tool", "vision-agent", "web", "alice");
    session.appendUserMessage("先截个图");
    session.appendAssistantMessage(
        new ProviderResponse(
            null,
            List.of(
                new com.qualityos.core.provider.ToolCallRequest(
                    "call-shot", "browser_take_screenshot", "{}")),
            null,
            com.qualityos.core.provider.FinishReason.TOOL_CALLS));
    session.appendToolResult(
        "call-shot",
        "browser_take_screenshot",
        com.qualityos.core.tool.ToolResult.success(
            "[image attached: mediaId=" + mediaId + "]", List.of(attachment)));
    session.appendAssistantMessage(
        new ProviderResponse(
            "旧结论", List.of(), null, com.qualityos.core.provider.FinishReason.STOP));
    session.appendUserMessage("现在问别的");

    // retainRecentImageTurns=0：历史单元里的工具截图也必须降级为文本占位。
    PromptBuildResult built = promptBuilder(0).buildWithBudget(session, visionProfile());
    List<ChatMessage> messages = built.request().messages();
    boolean keepsImagePart =
        messages.stream()
            .flatMap(message -> message.parts().stream())
            .anyMatch(part -> part instanceof ImagePart image && image.mediaId().equals(mediaId));
    assertThat(keepsImagePart).as("降级后不得再保留原图 ImagePart").isFalse();
    String allContent =
        messages.stream()
            .map(ChatMessage::content)
            .reduce("", (left, right) -> left + "\n" + right);
    assertThat(allContent).contains("[image omitted: mediaId=" + mediaId + "]");
    assertPairingIntact(messages);
  }

  // ---------- 装置 ----------

  private String savePng() {
    com.qualityos.core.media.MediaAttachment saved =
        mediaStore.save(
            new MediaStore.SaveCommand(PNG, "image/png", "default", "local", null, null, "alice"));
    return saved.mediaId();
  }

  private ImagePart storedImagePart(String mediaId) {
    com.qualityos.core.media.MediaAttachment attachment = mediaStore.find(mediaId).orElseThrow();
    return attachment.toImagePart("auto", "");
  }

  private static ImagePart imagePart(String mediaId) {
    return new ImagePart(mediaId, "image/png", "auto", "", PNG.length, "0".repeat(64));
  }

  private static ProviderRequest imageRequest(String mediaId) {
    return ProviderRequest.structured(
        List.of(
            ChatMessage.system("sys"),
            ChatMessage.user("看这张 UI 截图", List.of(imagePart(mediaId))),
            ChatMessage.user("看这张 UI 截图", List.of(imagePart(mediaId)))),
        List.of());
  }

  private SpringAiProviderServiceImpl service(String provider, String model) {
    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    ProvidersProperties properties =
        new ProvidersProperties(
            List.of(new ProvidersProperties.Provider(provider, "openai", "k", baseUrl)));
    return new SpringAiProviderServiceImpl(
        Map.of(
            provider,
            new com.qualityos.provider.ProviderChatModelFactory().build(properties).get(provider)),
        properties,
        new ToolSchemaAdapter(),
        (sessionId, p, m, usage, success, errorMessage, durationMs) -> {},
        new com.qualityos.provider.ConfiguredModelCapabilityRegistry(properties),
        null,
        mediaStore);
  }

  private static Profile profile(String provider, String model) {
    return new Profile(
        "vision-agent",
        null,
        null,
        new Profile.ProviderRef(provider, model, null),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        null);
  }

  private static Profile visionProfile() {
    return profile("openai", "gpt-4o");
  }

  private PromptBuilder promptBuilder(int retainTurns) {
    ContextBudgetPolicy policy = ContextBudgetPolicy.defaults();
    return new PromptBuilder(
        q04support.Q04MediaTestApplication.contextLoader(),
        EMPTY_CATALOG,
        null,
        java.time.ZoneOffset.UTC,
        policy,
        new CalibratingTokenEstimator(policy),
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        false,
        null,
        com.qualityos.core.prompt.ImageTokenBudget.DEFAULT,
        retainTurns);
  }

  private PromptBuilder promptBuilderWithWindow(int window) {
    ContextBudgetPolicy policy =
        new ContextBudgetPolicy(
            window,
            Math.max(1, window / 8),
            0.75,
            1.0,
            1.0,
            256,
            0.5,
            64,
            16,
            Duration.ofMinutes(1),
            false,
            0.7,
            4,
            2,
            512,
            Map.of());
    return new PromptBuilder(
        q04support.Q04MediaTestApplication.contextLoader(),
        EMPTY_CATALOG,
        null,
        java.time.ZoneOffset.UTC,
        policy,
        new CalibratingTokenEstimator(policy),
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        false,
        null,
        com.qualityos.core.prompt.ImageTokenBudget.DEFAULT,
        2);
  }

  /** 断言每条 ASSISTANT(toolCalls) 后都紧跟配对的 TOOL_RESULT（历史单元未被拆散）。 */
  private static void assertPairingIntact(List<ChatMessage> messages) {
    for (int index = 0; index < messages.size(); index++) {
      ChatMessage message = messages.get(index);
      if (message.role() == ChatMessage.Role.ASSISTANT && !message.toolCalls().isEmpty()) {
        int expected = message.toolCalls().size();
        for (int offset = 1; offset <= expected; offset++) {
          assertThat(index + offset).as("工具调用后必须紧跟配对的工具结果").isLessThan(messages.size());
          assertThat(messages.get(index + offset).role()).isEqualTo(ChatMessage.Role.TOOL_RESULT);
        }
      }
    }
  }

  /** 用生产同款 mapper 口径序列化会话历史（与 {@code JpaSessionManager.writeMessages} 一致）。 */
  private static String serializeMessages(Session session) {
    try {
      return new ObjectMapper().writeValueAsString(session.messages());
    } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
      throw new IllegalStateException(failure);
    }
  }

  /** 直接读库里真实写入的 JSON（验证「落盘形态」而不只是内存对象）。 */
  private String readPersistedMessages(String sessionId) throws Exception {
    try (Connection connection = dataSource.getConnection();
        java.sql.PreparedStatement statement =
            connection.prepareStatement(
                "SELECT messages_json FROM sessions WHERE session_id = ?")) {
      statement.setString(1, sessionId);
      try (ResultSet rows = statement.executeQuery()) {
        return rows.next() ? rows.getString(1) : "";
      }
    }
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] joined = new byte[first.length + second.length];
    System.arraycopy(first, 0, joined, 0, first.length);
    System.arraycopy(second, 0, joined, first.length, second.length);
    return joined;
  }

  private static String readBody(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
    try (InputStream input = exchange.getRequestBody()) {
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static String finalBody() {
    return "{\"id\":\"chatcmpl-q04\",\"model\":\"gpt-4o\",\"choices\":[{\"index\":0,"
        + "\"message\":{\"role\":\"assistant\",\"content\":\"我看到了截图。\"},"
        + "\"finish_reason\":\"stop\"}],"
        + "\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":3,\"total_tokens\":15}}";
  }

  private static Path tempWorkspace() {
    try {
      return Files.createTempDirectory("qualityos-q04-vision-ws-");
    } catch (IOException error) {
      throw new java.io.UncheckedIOException(error);
    }
  }

  private static String tempDb(String prefix) {
    try {
      Path file = Files.createTempFile(prefix, ".db");
      file.toFile().deleteOnExit();
      return file.toAbsolutePath().toString();
    } catch (IOException error) {
      throw new java.io.UncheckedIOException(error);
    }
  }
}

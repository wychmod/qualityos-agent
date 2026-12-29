package com.qualityos.boot.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.media.ImagePart;
import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.prompt.CalibratingTokenEstimator;
import com.qualityos.core.prompt.ContextBudgetPolicy;
import com.qualityos.core.prompt.ImageTokenBudget;
import com.qualityos.core.prompt.PromptBuilder;
import com.qualityos.core.provider.ChatMessage;
import com.qualityos.core.provider.FinishReason;
import com.qualityos.core.provider.ProviderRequest;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ProviderService;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.react.ReActLoop;
import com.qualityos.core.run.CancellationToken;
import com.qualityos.core.run.RunContext;
import com.qualityos.core.run.RunMode;
import com.qualityos.core.security.SensitiveDataSanitizer;
import com.qualityos.core.session.MessageRole;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionMessage;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolCatalog;
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.storage.media.MediaAttachmentRepository;
import com.qualityos.tool.mcp.McpToolAdapter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * PRD-Q04 / TC-Q04-03：MCP 截图附件回填闭环（真实链路集成测试）。
 *
 * <p>只有 MCP 传输、模型与工具执行器是替身；受管媒体存储（真 SQLite V1–V26 + 真落盘）、{@link McpToolAdapter}、 {@link
 * PromptBuilder} 与 {@link ReActLoop} 全部使用生产实现：
 *
 * <pre>
 * MCP ImageContent ──► McpToolAdapter（体积预判 + Magic Bytes 校验 + 真实 MediaStore 落库）
 *                   ──► ToolResult.attachments（轻量元数据 + 占位文本）
 *                   ──► SessionMessage.tool(...) 保留附件
 *                   ──► 真实 PromptBuilder 在同一 HistoryUnit 内发出视觉观察
 *                   ──► 下一轮 ProviderRequest 携带 ImagePart（视模型收到截图）
 * </pre>
 *
 * <p>同时钉住 TC-Q04-02 的负例：{@code tool_invocations.result_json} 的等价文本（{@link ToolResult#content()}）里
 * <b>没有</b> Base64，只有 {@code media_attachments} 行与 {@code mediaId}。
 */
@SpringBootTest(classes = q04support.Q04MediaTestApplication.class)
class McpScreenshotLoopTest {

  private static final String SESSION_ID = "s-q0403";
  private static final String PROFILE = "qa-ui";
  private static final String TOOL_NAME = "browser_take_screenshot";
  private static final String OWNER = "alice";
  private static final byte[] PNG =
      concat(
          new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A},
          "playwright-screenshot".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

  private static final Path WORKSPACE = tempWorkspace();
  private static final String DB_URL = "jdbc:sqlite:" + tempDb("qualityos-q04-mcp-");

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

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", () -> WORKSPACE.toString());
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  @Autowired private MediaStore mediaStore;
  @Autowired private MediaSecurityValidator validator;
  @Autowired private MediaAttachmentRepository repository;

  private PromptBuilder promptBuilder;
  private ToolExecutor toolExecutor;
  private final ObjectMapper mapper = new ObjectMapper();
  private final List<ProviderRequest> capturedRequests = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() {
    promptBuilder = newPromptBuilder();
    toolExecutor = mock(ToolExecutor.class);
  }

  @Test
  @DisplayName("TC-Q04-03：真实存储 + 真实 PromptBuilder，MCP 截图进入下一轮 ReAct 请求")
  void mcpScreenshotFeedsNextVisionTurn() {
    // ① MCP 端：一张真实 PNG 以 ImageContent(image/png) 返回。
    String base64 = Base64.getEncoder().encodeToString(PNG);
    QualityTool mcpTool = mcpToolReturningScreenshot(base64);
    when(toolExecutor.execute(any(), any()))
        .thenAnswer(invocation -> mcpTool.execute(mapper.createObjectNode()));

    // ② 模型脚本：第 1 轮要求截图，第 2 轮基于截图给出结论。
    ScriptedVisionProvider provider =
        new ScriptedVisionProvider(
            new ProviderResponse(
                null,
                List.of(new ToolCallRequest("call-shot", TOOL_NAME, "{}")),
                null,
                FinishReason.TOOL_CALLS),
            new ProviderResponse("截图显示登录按钮偏左 4px", List.of(), null, FinishReason.STOP));

    Session session = session();
    ReActLoop loop =
        new ReActLoop(
            provider,
            promptBuilder,
            toolExecutor,
            null,
            null,
            new SensitiveDataSanitizer(List.of()));

    ReActLoop.ReActOutcome.Finished finished;
    try (RunContext.Scope ignored = runContext()) {
      finished = loop.runWithReason(session, "截图看看登录页对齐", profile(3));
    }

    // ③ 结论：视觉模型收到截图并给出视觉判断。
    assertThat(finished.reply()).isEqualTo("截图显示登录按钮偏左 4px");
    assertThat(provider.calls()).isEqualTo(2);

    // ④ 一审工具结果：占位文本 + 轻量附件，绝无 Base64。
    ToolResult toolResult = lastToolResult(session);
    assertThat(toolResult.hasAttachments()).isTrue();
    MediaAttachment attachment = toolResult.attachments().get(0);
    assertThat(attachment.mediaId()).matches("^med_[0-9a-f]{16,32}$");
    assertThat(toolResult.content()).contains("[image attached:");
    assertThat(toolResult.content()).contains(attachment.mediaId());
    assertThat(toolResult.content())
        .as("tool_invocations.result_json 不得含 Base64")
        .doesNotContain(base64);
    assertThat(toolResult.content()).doesNotContain("data:image/png;base64,");

    // ⑤ 真实落库：media_attachments 行存在、绑定运行会话与属主、字节可原样回读。
    MediaAttachment stored = mediaStore.find(attachment.mediaId()).orElseThrow();
    assertThat(stored.sessionId()).isEqualTo(SESSION_ID);
    assertThat(stored.ownerPrincipalId()).isEqualTo(OWNER);
    assertThat(stored.runId()).isEqualTo("r-q0403");
    assertThat(mediaStore.readBytes(stored)).isEqualTo(PNG);
    assertThat(repository.findById(attachment.mediaId())).isPresent();

    // ⑥ 会话历史：TOOL 条目保留附件元数据，且正文里没有 Base64。
    SessionMessage toolMessage =
        session.messages().stream()
            .filter(message -> message.role() == MessageRole.TOOL)
            .findFirst()
            .orElseThrow();
    assertThat(toolMessage.attachments()).hasSize(1);
    assertThat(toolMessage.attachments().get(0).mediaId()).isEqualTo(attachment.mediaId());
    assertThat(toolMessage.content()).doesNotContain(base64);

    // ⑦ 下一轮真实 PromptBuilder 产出的 ProviderRequest：TOOL_RESULT 之后带配对视觉观察 ImagePart。
    ProviderRequest second = capturedRequests.get(1);
    assertThat(second.hasImages()).as("下一轮 ReAct 请求必须被判定为含图请求").isTrue();
    int toolResultIndex = -1;
    int observationIndex = -1;
    for (int index = 0; index < second.messages().size(); index++) {
      ChatMessage message = second.messages().get(index);
      if (message.role() == ChatMessage.Role.TOOL_RESULT) {
        toolResultIndex = index;
      }
      if (message.role() == ChatMessage.Role.USER
          && message.parts().stream()
              .anyMatch(
                  part ->
                      part instanceof ImagePart image
                          && image.mediaId().equals(attachment.mediaId()))) {
        observationIndex = index;
      }
    }
    assertThat(observationIndex)
        .as("下一轮 ReAct 请求必须携带 MCP 截图对应的 ImagePart 视觉观察")
        .isGreaterThanOrEqualTo(0);
    assertThat(toolResultIndex).isGreaterThanOrEqualTo(0);
    assertThat(observationIndex).as("视觉观察必须位于工具结果之后，保持工具配对连续").isGreaterThan(toolResultIndex);
    String wireLike =
        second.messages().stream().map(ChatMessage::content).reduce("", (a, b) -> a + "\n" + b);
    assertThat(wireLike).doesNotContain(base64);
    assertThat(second.content() == null ? "" : second.content()).doesNotContain(base64);
  }

  @Test
  @DisplayName("TC-Q04-03 负例：伪造 PNG（脚本头）的 ImageContent 被拒，工具结果只留拒绝占位、零附件")
  void spoofedMcpImageIsRejectedWithoutAttachment() {
    long rowsBefore = repository.count();
    String spoofedBase64 =
        Base64.getEncoder().encodeToString("<script>alert(1)</script>".getBytes());
    QualityTool mcpTool = mcpToolReturningScreenshot(spoofedBase64);
    when(toolExecutor.execute(any(), any()))
        .thenAnswer(invocation -> mcpTool.execute(mapper.createObjectNode()));

    ScriptedVisionProvider provider =
        new ScriptedVisionProvider(
            new ProviderResponse(
                null,
                List.of(new ToolCallRequest("call-shot", TOOL_NAME, "{}")),
                null,
                FinishReason.TOOL_CALLS),
            new ProviderResponse("无法查看该截图", List.of(), null, FinishReason.STOP));

    Session session = session();
    ReActLoop loop =
        new ReActLoop(
            provider,
            promptBuilder,
            toolExecutor,
            null,
            null,
            new SensitiveDataSanitizer(List.of()));
    try (RunContext.Scope ignored = runContext()) {
      loop.runWithReason(session, "截图看看", profile(3));
    }

    ToolResult toolResult = lastToolResult(session);
    assertThat(toolResult.success()).isTrue();
    assertThat(toolResult.attachments()).isEmpty();
    assertThat(toolResult.content()).contains("MAGIC_BYTES_MISMATCH");
    assertThat(toolResult.content()).doesNotContain(spoofedBase64);
    assertThat(repository.count()).isEqualTo(rowsBefore);
  }

  // ---------------------------------------------------------------- fixtures

  private PromptBuilder newPromptBuilder() {
    ContextBudgetPolicy policy = ContextBudgetPolicy.defaults();
    return new PromptBuilder(
        q04support.Q04MediaTestApplication.contextLoader(),
        EMPTY_CATALOG,
        null,
        ZoneOffset.UTC,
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
        ImageTokenBudget.DEFAULT,
        2);
  }

  /** 真正的 {@link McpToolAdapter}：MCP 客户端用最小替身，只覆盖 {@code callTool}；媒体存储为真实 Bean。 */
  private QualityTool mcpToolReturningScreenshot(String base64) {
    io.modelcontextprotocol.client.McpSyncClient client =
        mock(io.modelcontextprotocol.client.McpSyncClient.class);
    io.modelcontextprotocol.spec.McpSchema.Tool descriptor =
        new io.modelcontextprotocol.spec.McpSchema.Tool(
            TOOL_NAME,
            "截取当前页面截图",
            "{\"type\":\"object\",\"properties\":{}}",
            new io.modelcontextprotocol.spec.McpSchema.JsonSchema(
                "object", java.util.Map.of(), null, null, null, null),
            null,
            null,
            null);
    io.modelcontextprotocol.spec.McpSchema.CallToolResult result =
        new io.modelcontextprotocol.spec.McpSchema.CallToolResult(
            List.of(
                new io.modelcontextprotocol.spec.McpSchema.ImageContent(null, base64, "image/png")),
            false,
            null,
            null);
    lenient().when(client.callTool(any())).thenReturn(result);
    return new McpToolAdapter(
        client, descriptor, new SensitiveDataSanitizer(List.of()), mediaStore, validator);
  }

  private ToolResult lastToolResult(Session session) {
    return session.messages().stream()
        .filter(message -> message.role() == MessageRole.TOOL)
        .reduce((first, second) -> second)
        .map(
            message ->
                new ToolResult(
                    Boolean.TRUE.equals(message.success()),
                    message.content(),
                    null,
                    false,
                    message.attachments()))
        .orElseThrow();
  }

  private static RunContext.Scope runContext() {
    RunContext context =
        new RunContext(
            "r-q0403",
            null,
            SESSION_ID,
            "cli",
            RunMode.NORMAL,
            Instant.parse("2026-12-29T00:10:00Z"),
            new CancellationToken(),
            (type, payload) -> null);
    context.ownerPrincipalId(OWNER);
    return RunContext.open(context);
  }

  private static Session session() {
    return new Session(SESSION_ID, PROFILE, "cli", OWNER);
  }

  private static Profile profile(int maxIterations) {
    return new Profile(
        PROFILE,
        "UI 自动化 Agent",
        new Profile.Identity(PROFILE, "你是 UI 测试助手。"),
        new Profile.ProviderRef("stub", "gpt-4o", null),
        List.of(TOOL_NAME),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        new Profile.Settings(maxIterations, null));
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] joined = new byte[first.length + second.length];
    System.arraycopy(first, 0, joined, 0, first.length);
    System.arraycopy(second, 0, joined, first.length, second.length);
    return joined;
  }

  private static Path tempWorkspace() {
    try {
      return Files.createTempDirectory("qualityos-q04-mcp-ws-");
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

  /** 记录每次请求的脚本化 provider（视觉模型）。 */
  private final class ScriptedVisionProvider implements ProviderService {

    private final List<ProviderResponse> script;
    private final AtomicInteger cursor = new AtomicInteger();

    ScriptedVisionProvider(ProviderResponse... responses) {
      this.script = List.of(responses);
    }

    @Override
    public ProviderResponse chat(String sessionId, Profile profile, ProviderRequest request) {
      capturedRequests.add(request);
      int index = Math.min(cursor.getAndIncrement(), script.size() - 1);
      return script.get(index);
    }

    int calls() {
      return cursor.get();
    }
  }
}

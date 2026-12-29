package com.qualityos.boot.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.profile.Profile;
import com.qualityos.core.prompt.PromptBuildResult;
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
import com.qualityos.core.tool.ToolExecutor;
import com.qualityos.core.tool.ToolResult;
import com.qualityos.tool.mcp.McpToolAdapter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * PRD-Q04 / TC-Q04-03：MCP 截图附件回填闭环。
 *
 * <p>链路全程真实（只有 MCP 传输与模型是替身）：
 *
 * <pre>
 * MCP ImageContent ──► McpToolAdapter（体积预判 + Magic Bytes 校验 + MediaStore 落库）
 *                   ──► ToolResult.attachments（轻量元数据 + 占位文本）
 *                   ──► SessionMessage.tool(...) 保留附件
 *                   ──► PromptBuilder 在同一 HistoryUnit 内发出视觉观察
 *                   ──► 下一轮 ProviderRequest 携带 ImagePart（视模型收到截图）
 * </pre>
 *
 * <p>同时钉住 TC-Q04-02 的负例：{@code tool_invocations.result_json} 的等价文本（{@link ToolResult#content()}）里
 * <b>没有</b> Base64，只有 {@code media_attachments} 行与 {@code mediaId}。
 */
@ExtendWith(MockitoExtension.class)
class McpScreenshotLoopTest {

  private static final String SESSION_ID = "s-q0403";
  private static final String PROFILE = "qa-ui";
  private static final String TOOL_NAME = "browser_take_screenshot";
  private static final byte[] PNG =
      concat(
          new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A},
          "playwright-screenshot".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

  @Mock MediaStore mediaStore;
  @Mock PromptBuilder promptBuilder;
  @Mock ToolExecutor toolExecutor;

  private final ObjectMapper mapper = new ObjectMapper();
  private final List<ProviderRequest> capturedRequests = new CopyOnWriteArrayList<>();
  private final List<MediaStore.SaveCommand> saveCommands = new CopyOnWriteArrayList<>();

  @TempDir Path workspace;

  @BeforeEach
  void setUp() {
    lenient()
        .when(promptBuilder.buildWithBudget(any(), any()))
        .thenAnswer(invocation -> assembled((Session) invocation.getArgument(0)));
  }

  @Test
  @DisplayName("TC-Q04-03：MCP 截图登记为 media_attachments，下一轮 ReAct 请求携带该截图，最终给出视觉结论")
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

    // ⑤ 会话历史：TOOL 条目保留附件元数据，且正文里没有 Base64。
    SessionMessage toolMessage =
        session.messages().stream()
            .filter(message -> message.role() == MessageRole.TOOL)
            .findFirst()
            .orElseThrow();
    assertThat(toolMessage.attachments()).hasSize(1);
    assertThat(toolMessage.attachments().get(0).mediaId()).isEqualTo(attachment.mediaId());
    assertThat(toolMessage.content()).doesNotContain(base64);

    // ⑥ 下一轮请求：ProviderRequest 携带该截图（作为 ImagePart），仍无 Base64。
    ProviderRequest second = capturedRequests.get(1);
    boolean carriesImage =
        second.messages().stream()
            .flatMap(message -> message.parts().stream())
            .anyMatch(
                part ->
                    part instanceof com.qualityos.core.media.ImagePart image
                        && image.mediaId().equals(attachment.mediaId()));
    assertThat(carriesImage).as("下一轮 ReAct 请求必须携带 MCP 截图").isTrue();
    String wireLike =
        second.messages().stream().map(ChatMessage::content).reduce("", (a, b) -> a + "\n" + b);
    assertThat(wireLike).doesNotContain(base64);

    // ⑦ 落库调用：只写字节与元数据，MIME 已由 Magic Bytes 核对。
    assertThat(saveCommands).hasSize(1);
    assertThat(saveCommands.get(0).mimeType()).isEqualTo("image/png");
    assertThat(saveCommands.get(0).bytes()).isEqualTo(PNG);
  }

  @Test
  @DisplayName("TC-Q04-03 负例：伪造 PNG（脚本头）的 ImageContent 被拒，工具结果只留拒绝占位、零附件")
  void spoofedMcpImageIsRejectedWithoutAttachment() {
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
    assertThat(saveCommands).isEmpty();
  }

  // ---------------------------------------------------------------- fixtures

  /** 真正的 {@link McpToolAdapter}：MCP 客户端用最小替身，只覆盖 {@code callTool}。 */
  private QualityTool mcpToolReturningScreenshot(String base64) {
    io.modelcontextprotocol.client.McpSyncClient client =
        org.mockito.Mockito.mock(io.modelcontextprotocol.client.McpSyncClient.class);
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
    // 存储替身：把 SaveCommand 记下来并返回一条真实形态的元数据（避免依赖 JPA 事务）。
    lenient()
        .when(mediaStore.save(any()))
        .thenAnswer(
            invocation -> {
              MediaStore.SaveCommand command = invocation.getArgument(0);
              saveCommands.add(command);
              String mime =
                  MediaSecurityValidator.validateContent(command.mimeType(), command.bytes());
              return new MediaAttachment(
                  "med_" + "ab".repeat(16),
                  command.projectId(),
                  command.env(),
                  command.sessionId(),
                  command.runId(),
                  command.ownerPrincipalId(),
                  mime,
                  command.bytes().length,
                  "f".repeat(64),
                  command.projectId() + "/" + command.env() + "/med.png",
                  Instant.parse("2026-12-29T00:00:00Z"));
            });
    return new McpToolAdapter(
        client,
        descriptor,
        new SensitiveDataSanitizer(List.of()),
        mediaStore,
        new MediaSecurityValidator());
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

  /** PromptBuilder 的替身产物：把会话里已产生的工具附件翻成结构化消息（模拟生产的同一 HistoryUnit 视觉观察）。 */
  private PromptBuildResult assembled(Session session) {
    List<ChatMessage> messages = new ArrayList<>();
    for (SessionMessage message : session.messages()) {
      if (message.role() == MessageRole.TOOL && !message.attachments().isEmpty()) {
        // 生产口径：工具截图在同一历史单元内以用户侧视觉观察补齐。
        messages.add(
            ChatMessage.user(
                "[image observation from tool " + message.toolName() + "]",
                message.attachments().stream()
                    .<com.qualityos.core.media.ContentPart>map(
                        attachment -> attachment.toImagePart("auto", ""))
                    .toList()));
      }
    }
    return new PromptBuildResult(
        ProviderRequest.structured(List.copyOf(messages), List.of()), null, 42, List.of(), null);
  }

  private static RunContext.Scope runContext() {
    return RunContext.open(
        new RunContext(
            "r-q0403",
            null,
            SESSION_ID,
            "cli",
            RunMode.NORMAL,
            Instant.parse("2026-12-29T00:10:00Z"),
            new CancellationToken(),
            (type, payload) -> null));
  }

  private static Session session() {
    return new Session(SESSION_ID, PROFILE, "cli", "u-1");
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

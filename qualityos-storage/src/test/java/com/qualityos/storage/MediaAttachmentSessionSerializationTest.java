package com.qualityos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.checkpoint.SessionHistoryCodec;
import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.session.MessageRole;
import com.qualityos.core.session.Session;
import com.qualityos.core.session.SessionMessage;
import com.qualityos.core.tool.ToolResult;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PRD-Q04 回归：工具返回的受管附件必须能随会话落库并原样回读。
 *
 * <p><b>为什么单独立这一条</b>：Q04 初版的 {@link MediaAttachment} 带 {@code Instant createdAt}，而 {@link
 * JpaSessionManager} 与 {@link SessionHistoryCodec} 用的都是裸 {@code new ObjectMapper()} （未注册 JavaTime
 * 模块，模块本身也不在本模块依赖里）。结果是「MCP 工具返回截图后整条会话写不进库」—— 序列化直接抛 {@code
 * InvalidDefinitionException}。既有用例要么走内存对象、要么用 mock，没有一个走过 「附件 → 序列化 → 反序列化」这条链路，所以 CI 全绿也没拦住。
 *
 * <p>本条钉住三点：裸 mapper 能序列化带附件消息、回读后附件字段逐项相等、纯文本消息的 JSON 形态不变。
 */
class MediaAttachmentSessionSerializationTest {

  private static final String MEDIA_ID = "med_0123456789abcdef0123456789abcdef";

  private static MediaAttachment attachment(Instant createdAt) {
    return new MediaAttachment(
        MEDIA_ID,
        "default",
        "local",
        "s-media",
        "run-1",
        "alice",
        "image/png",
        2048L,
        "b".repeat(64),
        "default/local/" + MEDIA_ID + ".png",
        "high",
        "playwright screenshot",
        createdAt);
  }

  /** 与 JpaSessionManager 运行期同一个裸 mapper 反序列化。 */
  private static Session roundTrip(List<SessionMessage> messages) {
    try {
      String json =
          new com.fasterxml.jackson.databind.ObjectMapper()
              .configure(
                  com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                  false)
              .writeValueAsString(messages);
      return JpaSessionManager.parseMessagesForTest(json, "s-media", "agent", "web");
    } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
      throw new AssertionError("带附件的会话序列化失败：" + failure.getMessage(), failure);
    }
  }

  @Test
  @DisplayName("工具附件随会话落库：裸 ObjectMapper 可序列化，回读逐项相等")
  void toolAttachmentSurvivesSessionPersistence() {
    Instant createdAt = Instant.parse("2026-12-29T10:00:00Z");
    SessionMessage toolMessage =
        SessionMessage.tool(
            "call-shot",
            "playwright_screenshot",
            ToolResult.success("screenshot", List.of(attachment(createdAt))));

    List<SessionMessage> restored = roundTrip(List.of(toolMessage)).messages();

    assertThat(restored).hasSize(1);
    SessionMessage message = restored.get(0);
    assertThat(message.role()).isEqualTo(MessageRole.TOOL);
    assertThat(message.toolCallId()).isEqualTo("call-shot");
    assertThat(message.attachments()).hasSize(1);

    MediaAttachment back = message.attachments().get(0);
    assertThat(back.mediaId()).isEqualTo(MEDIA_ID);
    assertThat(back.projectId()).isEqualTo("default");
    assertThat(back.env()).isEqualTo("local");
    assertThat(back.sessionId()).isEqualTo("s-media");
    assertThat(back.runId()).isEqualTo("run-1");
    assertThat(back.ownerPrincipalId()).isEqualTo("alice");
    assertThat(back.mimeType()).isEqualTo("image/png");
    assertThat(back.sizeBytes()).isEqualTo(2048L);
    assertThat(back.sha256()).isEqualTo("b".repeat(64));
    assertThat(back.storageKey()).isEqualTo("default/local/" + MEDIA_ID + ".png");
    assertThat(back.detailLevel()).isEqualTo("high");
    assertThat(back.altText()).isEqualTo("playwright screenshot");
    assertThat(back.createdAt()).isEqualTo(createdAt);
  }

  @Test
  @DisplayName("纯文本消息的 JSON 形态不变：不出现 parts / attachments 键")
  void plainTextJsonIsUnchanged() {
    SessionMessage user =
        new SessionMessage(MessageRole.USER, "hello", List.of(), null, null, null);
    Session restored = roundTrip(List.of(user));
    assertThat(restored.messages()).hasSize(1);
    assertThat(restored.messages().get(0).content()).isEqualTo("hello");
    assertThat(restored.messages().get(0).attachments()).isEmpty();
    assertThat(restored.messages().get(0).parts()).isEmpty();
  }

  @Test
  @DisplayName("createdAt 为脏值时回读回落 EPOCH，不让整段会话读不出来")
  void unparseableCreatedAtFallsBackToEpoch() {
    String json =
        "[{\"role\":\"TOOL\",\"content\":\"ok\",\"toolCalls\":[],\"toolName\":\"mcp_shot\","
            + "\"success\":true,\"toolCallId\":\"c1\",\"attachments\":[{\"mediaId\":\""
            + MEDIA_ID
            + "\",\"projectId\":\"default\",\"env\":\"local\",\"mimeType\":\"image/png\","
            + "\"sizeBytes\":10,\"sha256\":\"cc\",\"storageKey\":\"default/local/x.png\","
            + "\"detailLevel\":\"auto\",\"altText\":\"\",\"createdAt\":\"not-a-timestamp\"}]}]";

    Session restored = JpaSessionManager.parseMessagesForTest(json, "s-dirty", "agent", "web");

    assertThat(restored.messages()).hasSize(1);
    assertThat(restored.messages().get(0).attachments()).hasSize(1);
    assertThat(restored.messages().get(0).attachments().get(0).createdAt())
        .isEqualTo(Instant.EPOCH);
  }
}

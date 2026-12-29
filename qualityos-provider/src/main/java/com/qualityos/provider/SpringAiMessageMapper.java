package com.qualityos.provider;

import com.qualityos.core.media.ContentPart;
import com.qualityos.core.media.ImagePart;
import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.media.MediaValidationException;
import com.qualityos.core.provider.ChatMessage;
import com.qualityos.core.provider.ProviderRequest;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;

/**
 * 中立 {@link ChatMessage} → Spring AI 原生消息翻译器（020 research D-03）。
 *
 * <p>只做 DTO 转换、不执行工具；连续 {@code TOOL_RESULT} 合并为一个 {@link ToolResponseMessage}， 其响应列表按原序展开为独立的上游
 * {@code role="tool"} 消息。
 *
 * <p>PRD-Q04：{@code USER} 消息里带 {@link ImagePart} 时，按 {@code mediaId} 从 {@link MediaStore} 读出字节，构造
 * {@link Media} 挂到 {@link UserMessage}。读不到（缺失 / 越权 / 超限）时<b>不静默丢图</b>：整条用户消息降级为文本（其中包含 {@code
 * [image unavailable: mediaId=...]}），并在日志里留下可定位的 WARN——静默丢图会让模型基于残缺证据给出错觉结论。
 */
public class SpringAiMessageMapper {

  private static final Logger LOG = LoggerFactory.getLogger(SpringAiMessageMapper.class);

  private final MediaStore mediaStore;

  /** 无存储的兼容装配：含图消息降级为带占位文本的纯文本消息（不抛异常，也不静默丢图）。 */
  public SpringAiMessageMapper() {
    this(null);
  }

  /**
   * @param mediaStore 受管媒体读取口；null 时含图消息降级为占位文本
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：MediaStore 是注入的受管媒体读取口（本类只调用 find/readBytes，不修改、不返回它，也无暴露它的 getter）；"
              + "依赖注入本就必须持有协作者引用。撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public SpringAiMessageMapper(MediaStore mediaStore) {
    this.mediaStore = mediaStore;
  }

  /**
   * 翻译结构化消息；空表时退回单条 {@link UserMessage}（16 节兼容行为）。
   *
   * @param request 本次请求
   * @return Spring AI 消息列表
   */
  public List<Message> toSpringAiMessages(ProviderRequest request) {
    if (request == null || !request.hasStructuredMessages()) {
      return List.of(new UserMessage(request == null ? "" : orEmpty(request.content())));
    }
    List<Message> messages = new ArrayList<>(request.messages().size());
    List<ToolResponseMessage.ToolResponse> pendingResponses = new ArrayList<>();
    for (ChatMessage message : request.messages()) {
      if (message.role() == ChatMessage.Role.TOOL_RESULT) {
        pendingResponses.add(
            new ToolResponseMessage.ToolResponse(
                message.toolCallId(), message.toolName(), orEmpty(message.content())));
        continue;
      }
      flushToolResponses(messages, pendingResponses);
      messages.add(toSpringAiMessage(message));
    }
    flushToolResponses(messages, pendingResponses);
    return List.copyOf(messages);
  }

  private static void flushToolResponses(
      List<Message> messages, List<ToolResponseMessage.ToolResponse> pending) {
    if (pending.isEmpty()) {
      return;
    }
    messages.add(ToolResponseMessage.builder().responses(List.copyOf(pending)).build());
    pending.clear();
  }

  private Message toSpringAiMessage(ChatMessage message) {
    return switch (message.role()) {
      case SYSTEM -> new SystemMessage(orEmpty(message.content()));
      case USER -> toUserMessage(message);
      case ASSISTANT -> toAssistantMessage(message);
      case TOOL_RESULT -> throw new IllegalArgumentException("TOOL_RESULT 必须由调用方合并处理");
    };
  }

  /** PRD-Q04：用户消息按需装配 {@link Media}；无图时与既有行为逐字节一致。 */
  private Message toUserMessage(ChatMessage message) {
    if (message.parts().isEmpty()) {
      return new UserMessage(orEmpty(message.content()));
    }
    List<Media> media = new ArrayList<>();
    StringBuilder text = new StringBuilder(orEmpty(message.content()));
    for (ContentPart part : message.parts()) {
      if (part instanceof ImagePart image) {
        Media resolved = resolve(image, text);
        if (resolved != null) {
          media.add(resolved);
        }
      } else if (part.text() != null && !part.text().isEmpty()) {
        if (text.length() > 0) {
          text.append('\n');
        }
        text.append(part.text());
      }
    }
    if (media.isEmpty()) {
      return new UserMessage(text.toString());
    }
    return UserMessage.builder().text(text.toString()).media(media).build();
  }

  /** 从存储读字节构造 {@link Media}；失败时把占位说明追加进文本并返回 null。 */
  private Media resolve(ImagePart image, StringBuilder text) {
    if (mediaStore == null) {
      appendPlaceholder(text, "unavailable", image.mediaId());
      return null;
    }
    try {
      MediaAttachment attachment =
          mediaStore
              .find(image.mediaId())
              .orElseThrow(() -> MediaValidationException.notFound(image.mediaId()));
      byte[] bytes = mediaStore.readBytes(attachment);
      MimeType mimeType = MimeTypeUtils.parseMimeType(attachment.mimeType());
      return Media.builder().mimeType(mimeType).data(bytes).id(image.mediaId()).build();
    } catch (RuntimeException failure) {
      // 不静默丢图：让模型知道"这里本该有一张图"，同时日志留下可定位原因（不回显字节）。
      LOG.warn(
          "图片附件读取失败，已降级为占位文本：mediaId={} reason={}",
          safe(image.mediaId()),
          safe(failure.getMessage()));
      appendPlaceholder(text, "unavailable", image.mediaId());
      return null;
    }
  }

  private static void appendPlaceholder(StringBuilder text, String state, String mediaId) {
    if (text.length() > 0) {
      text.append('\n');
    }
    text.append("[image ").append(state).append(": mediaId=").append(orEmpty(mediaId)).append(']');
  }

  private static AssistantMessage toAssistantMessage(ChatMessage message) {
    if (message.toolCalls().isEmpty()) {
      return new AssistantMessage(orEmpty(message.content()));
    }
    List<AssistantMessage.ToolCall> calls =
        message.toolCalls().stream()
            .map(
                call ->
                    new AssistantMessage.ToolCall(
                        call.id(), "function", call.name(), call.argumentsJson()))
            .toList();
    return AssistantMessage.builder().content(orEmpty(message.content())).toolCalls(calls).build();
  }

  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }

  private static String safe(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }
}

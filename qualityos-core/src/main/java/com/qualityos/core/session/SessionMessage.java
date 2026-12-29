package com.qualityos.core.session;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.qualityos.core.media.ContentPart;
import com.qualityos.core.media.ImagePart;
import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.provider.ProviderResponse;
import com.qualityos.core.provider.ToolCallRequest;
import com.qualityos.core.tool.ToolResult;
import java.util.List;

/**
 * 会话内一条往来记录（只读）：区分角色与各自携带的附加信息（技术方案 §4）。
 *
 * <p>{@code toolCalls} 仅 {@link MessageRole#ASSISTANT} 消息可非空；{@code toolName}/{@code success} 仅
 * {@link MessageRole#TOOL} 消息携带。构造经静态工厂，保证各角色字段口径一致。
 *
 * <p>PRD-Q04：新增 {@code parts}（用户消息的图文内容块）与 {@code attachments}（工具返回的受管附件）。两者都只存轻量元数据， <b>绝不</b>含
 * Base64，因此 {@code sessions.messages_json} 不会因传图而膨胀（FR-002 / FR-004）。纯文本会话这两列为空表，
 * {@code @JsonInclude(NON_EMPTY)} 让旧历史 JSON 逐字节不变（FR-001）。
 *
 * @param role 角色
 * @param content 文本（工具结果条目：成功为结果内容、失败为原因）
 * @param toolCalls 模型提出的工具调用请求（非 ASSISTANT 恒为空表）
 * @param toolName 工具名（仅 TOOL 条目）
 * @param success 工具成败（仅 TOOL 条目；其余为 null）
 * @param toolCallId 与前一条 ASSISTANT.toolCalls[].id 配对的调用标识（仅 TOOL 条目；旧会话为 null）
 * @param parts 用户消息的多模态内容块（PRD-Q04；空表 = 纯文本）
 * @param attachments 工具结果携带的受管附件（PRD-Q04；空表 = 无图）
 */
public record SessionMessage(
    MessageRole role,
    String content,
    List<ToolCallRequest> toolCalls,
    String toolName,
    Boolean success,
    String toolCallId,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ContentPart> parts,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<MediaAttachment> attachments) {

  public SessionMessage {
    toolCalls = (toolCalls == null) ? List.of() : List.copyOf(toolCalls);
    parts = (parts == null) ? List.of() : List.copyOf(parts);
    attachments = (attachments == null) ? List.of() : List.copyOf(attachments);
  }

  /** 020 既有 6 参构造兼容（PRD-Q04 前）：纯文本，无图。 */
  public SessionMessage(
      MessageRole role,
      String content,
      List<ToolCallRequest> toolCalls,
      String toolName,
      Boolean success,
      String toolCallId) {
    this(role, content, toolCalls, toolName, success, toolCallId, List.of(), List.of());
  }

  /** 向后兼容旧 5 参构造（toolCallId = null）。 */
  public SessionMessage(
      MessageRole role,
      String content,
      List<ToolCallRequest> toolCalls,
      String toolName,
      Boolean success) {
    this(role, content, toolCalls, toolName, success, null, List.of(), List.of());
  }

  /** 用户消息。 */
  public static SessionMessage user(String content) {
    return new SessionMessage(MessageRole.USER, content, List.of(), null, null);
  }

  /** PRD-Q04：带图片的用户消息（{@code content} 为原文本，{@code parts} 承载图与文）。 */
  public static SessionMessage user(String content, List<ContentPart> parts) {
    return new SessionMessage(
        MessageRole.USER, content, List.of(), null, null, null, parts, List.of());
  }

  /** 模型输出（保留其提出的工具调用请求，供后续轮参考）。 */
  public static SessionMessage assistant(ProviderResponse response) {
    return new SessionMessage(
        MessageRole.ASSISTANT, response.content(), response.toolCalls(), null, null);
  }

  /** 工具结果（成功记内容、失败记原因；成败标识随条目保留）。旧会话路径不写入 toolCallId。 */
  public static SessionMessage tool(String toolName, ToolResult result) {
    return tool(null, toolName, result);
  }

  /** 020 起 ReActLoop 使用：显式保存上游 {@code call.id()}，供真实配对还原。 */
  public static SessionMessage tool(String toolCallId, String toolName, ToolResult result) {
    String text = result.success() ? result.content() : result.errorMessage();
    return new SessionMessage(
        MessageRole.TOOL,
        text,
        List.of(),
        toolName,
        result.success(),
        toolCallId,
        List.of(),
        result.attachments());
  }

  /** 本消息携带的图片块（仅 USER 可能非空）。 */
  public List<ImagePart> images() {
    if (parts.isEmpty()) {
      return List.of();
    }
    return parts.stream().filter(ImagePart.class::isInstance).map(ImagePart.class::cast).toList();
  }

  /** 是否携带任何图片（用户附件或工具附件）。 */
  public boolean hasImages() {
    return !images().isEmpty() || !attachments.isEmpty();
  }
}

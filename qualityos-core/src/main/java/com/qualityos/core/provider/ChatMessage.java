package com.qualityos.core.provider;

import com.qualityos.core.media.ContentPart;
import java.util.List;
import java.util.Objects;

/**
 * 中立的多角色消息（020 契约 §1）：不含任何 Spring AI 类型，由 provider 模块翻译为上游协议消息。
 *
 * <p>角色字段不变量在构造期强校验：{@code TOOL_RESULT} 必须携带非空白 {@code toolCallId} 与 {@code toolName}， 其余角色不得携带；只有
 * {@code ASSISTANT} 允许携带非空 {@code toolCalls}。
 *
 * <p>PRD-Q04：新增可选 {@code parts}（{@link ContentPart} 列表）。只有 {@code USER} 允许携带图片块；纯文本消息保持空表，既有 5
 * 参构造与工厂方法逐字节不变。图片块里只有 {@code mediaId} 等元数据，<b>绝不</b>含 Base64（FR-004）。
 *
 * @param role 角色
 * @param content 正文；{@code TOOL_RESULT} 与 {@code SYSTEM}/{@code USER} 不得为 null
 * @param toolCalls 模型发起的工具调用（仅 ASSISTANT 可非空）
 * @param toolCallId 对应的上游工具调用标识（仅 TOOL_RESULT）
 * @param toolName 工具名（仅 TOOL_RESULT）
 * @param parts 多模态内容块（PRD-Q04；仅 USER 可非空，空表 = 纯文本）
 */
public record ChatMessage(
    Role role,
    String content,
    List<ToolCallRequest> toolCalls,
    String toolCallId,
    String toolName,
    List<ContentPart> parts) {

  /** 原生消息角色。 */
  public enum Role {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL_RESULT
  }

  public ChatMessage {
    Objects.requireNonNull(role, "role 不能为空");
    toolCalls = (toolCalls == null) ? List.of() : List.copyOf(toolCalls);
    parts = (parts == null) ? List.of() : List.copyOf(parts);
    if (role == Role.TOOL_RESULT) {
      if (toolCallId == null || toolCallId.isBlank()) {
        throw new IllegalArgumentException("TOOL_RESULT 的 toolCallId 不能为空");
      }
      if (toolName == null || toolName.isBlank()) {
        throw new IllegalArgumentException("TOOL_RESULT 的 toolName 不能为空");
      }
      if (!toolCalls.isEmpty()) {
        throw new IllegalArgumentException("TOOL_RESULT 不得携带 toolCalls");
      }
    } else if (toolCallId != null || toolName != null) {
      throw new IllegalArgumentException(role + " 不得携带 toolCallId / toolName");
    }
    if (role != Role.ASSISTANT && !toolCalls.isEmpty()) {
      throw new IllegalArgumentException(role + " 不得携带 toolCalls");
    }
    if (role != Role.USER && !parts.isEmpty()) {
      throw new IllegalArgumentException(role + " 不得携带多模态 parts（仅 USER 可带图）");
    }
  }

  /** 020 既有 5 参兼容构造：纯文本 / 纯工具消息（{@code parts} 为空表）。 */
  public ChatMessage(
      Role role,
      String content,
      List<ToolCallRequest> toolCalls,
      String toolCallId,
      String toolName) {
    this(role, content, toolCalls, toolCallId, toolName, List.of());
  }

  /** 系统指令。 */
  public static ChatMessage system(String content) {
    return new ChatMessage(Role.SYSTEM, content == null ? "" : content, List.of(), null, null);
  }

  /** 用户消息。 */
  public static ChatMessage user(String content) {
    return new ChatMessage(Role.USER, content == null ? "" : content, List.of(), null, null);
  }

  /** PRD-Q04：带多模态内容块的用户消息（{@code content} 为拍平文本副本，{@code parts} 承载图与文）。 */
  public static ChatMessage user(String content, List<ContentPart> parts) {
    return new ChatMessage(
        Role.USER,
        content == null ? "" : content,
        List.of(),
        null,
        null,
        parts == null ? List.of() : parts);
  }

  /** 助手消息（可携带工具调用）。 */
  public static ChatMessage assistant(String content, List<ToolCallRequest> toolCalls) {
    return new ChatMessage(Role.ASSISTANT, content, toolCalls, null, null);
  }

  /** 工具结果（必须与某个 {@code AssistantMessage.ToolCall.id()} 配对）。 */
  public static ChatMessage toolResult(String toolCallId, String toolName, String content) {
    return new ChatMessage(
        Role.TOOL_RESULT, content == null ? "" : content, List.of(), toolCallId, toolName);
  }

  /** 是否携带任何图片块（供能力门禁判断是否需要视觉模型）。 */
  public boolean hasImages() {
    for (ContentPart part : parts) {
      if (part instanceof com.qualityos.core.media.ImagePart) {
        return true;
      }
    }
    return false;
  }
}

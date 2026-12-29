package com.qualityos.core.tool;

import com.qualityos.core.media.MediaAttachment;
import java.util.List;

/**
 * 工具执行结果（技术方案 §6.1）：成功标识、结果内容、错误信息、是否可重试。
 *
 * <p>PRD-Q04：新增 {@code attachments}——MCP 工具（如 Playwright 截图）返回的 {@code ImageContent}
 * 会先登记为受管附件，再把轻量元数据 挂到这里，供下一轮 ReAct 作为视觉证据回填。{@code content} 里只有 {@code [image attachment: ...]}
 * 占位文本，<b>绝不</b>是 Base64（FR-004）。既有 4 参构造与两个工厂方法保持不变（{@code attachments} 为空表）。
 *
 * @param success 是否成功
 * @param content 结果内容（成功时）
 * @param errorMessage 错误信息（失败时）
 * @param retryable 失败是否可重试
 * @param attachments 受管附件（PRD-Q04；空表 = 无图）
 */
public record ToolResult(
    boolean success,
    String content,
    String errorMessage,
    boolean retryable,
    List<MediaAttachment> attachments) {

  public ToolResult {
    attachments = (attachments == null) ? List.of() : List.copyOf(attachments);
  }

  /** 既有 4 参构造兼容：无附件。 */
  public ToolResult(boolean success, String content, String errorMessage, boolean retryable) {
    this(success, content, errorMessage, retryable, List.of());
  }

  /** 成功结果。 */
  public static ToolResult success(String content) {
    return new ToolResult(true, content, null, false);
  }

  /** PRD-Q04：带受管附件的成功结果（占位文本 + 附件元数据）。 */
  public static ToolResult success(String content, List<MediaAttachment> attachments) {
    return new ToolResult(true, content, null, false, attachments);
  }

  /** 失败结果。 */
  public static ToolResult failure(String errorMessage, boolean retryable) {
    return new ToolResult(false, null, errorMessage, retryable);
  }

  /** 是否携带受管附件。 */
  public boolean hasAttachments() {
    return !attachments.isEmpty();
  }
}

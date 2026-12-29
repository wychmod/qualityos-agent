package com.qualityos.web.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * 一条会话往来记录（26 节）。
 *
 * <p>{@code toolName}/{@code success} 仅 {@code TOOL} 角色携带；不输出模型提出的原始工具调用参数，避免把内部约定扩大为对外契约。
 *
 * <p>PRD-Q04：新增可选 {@code attachments}（用户附图或工具截图），供会话页渲染历史缩略图。空表时不输出该键，既有响应形状不变。
 *
 * @param role 角色
 * @param content 文本
 * @param toolName 工具名（仅 TOOL）
 * @param success 工具成败（仅 TOOL）
 * @param attachments 受管附件引用（空表 = 无图）
 */
public record MessageView(
    String role,
    String content,
    String toolName,
    Boolean success,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<MediaRefView> attachments) {

  /** 构造期折成不可变副本：ViewModel 一旦离开控制器就不应再被改动。 */
  public MessageView {
    attachments = attachments == null ? List.of() : List.copyOf(attachments);
  }

  /** 26 节既有 4 参兼容构造：无附件。 */
  public MessageView(String role, String content, String toolName, Boolean success) {
    this(role, content, toolName, success, List.of());
  }
}

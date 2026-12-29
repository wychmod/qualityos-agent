package com.qualityos.core.media;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * 多模态消息内容块（PRD-Q04 FR-001）：一段文本或一张受管图片。
 *
 * <p>密封接口只允许 {@link TextPart} 与 {@link ImagePart} 两种实现，序列化用 {@code type} 判别字段（{@code "text"} /
 * {@code "image"}）。图片块只携带 {@code mediaId} 等轻量元数据，<b>绝不</b>承载 Base64 原文——二进制只在组装上游请求时按需从 {@link
 * MediaStore} 流式读取。
 *
 * <p>纯文本消息的 {@code parts} 保持空表，因此既有会话 JSON 与历史单测逐字节不变（FR-001 向后兼容）。
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
  @JsonSubTypes.Type(value = TextPart.class, name = "text"),
  @JsonSubTypes.Type(value = ImagePart.class, name = "image")
})
public sealed interface ContentPart permits TextPart, ImagePart {

  /** 该块的纯文本表达（图片为占位描述），供旧式拍平渲染与预算估算使用。 */
  String text();
}

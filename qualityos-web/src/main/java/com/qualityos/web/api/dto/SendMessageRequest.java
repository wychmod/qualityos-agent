package com.qualityos.web.api.dto;

import java.util.List;

/**
 * 发消息请求（26 节）：单条内容上限 32KB，空白视为非法。
 *
 * <p>068：新增可选 {@code outputSchema}；为空时行为与 26 节完全一致。
 *
 * <p>PRD-Q04：新增可选 {@code mediaIds}（本轮附图，上限 {@code
 * qualityos.media.max-images-per-request}）。空表时与既有行为逐字节 一致。纯图消息允许 {@code content} 为空串（由 {@code
 * ApiConstraints.requireMessageOrMedia} 放行）。
 *
 * @param content 用户消息
 * @param outputSchema 期望的结构化输出声明（可空）
 * @param mediaIds 受管图片标识（可空）
 */
public record SendMessageRequest(
    String content, OutputSchemaRequest outputSchema, List<String> mediaIds) {

  public SendMessageRequest {
    mediaIds = mediaIds == null ? List.of() : List.copyOf(mediaIds);
  }

  /** 068 的 2 参兼容构造：未附带图片。 */
  public SendMessageRequest(String content, OutputSchemaRequest outputSchema) {
    this(content, outputSchema, List.of());
  }

  /** 26 节既有 1 参构造兼容。 */
  public SendMessageRequest(String content) {
    this(content, null, List.of());
  }
}

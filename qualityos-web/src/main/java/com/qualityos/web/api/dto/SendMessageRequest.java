package com.qualityos.web.api.dto;

/**
 * 发消息请求（26 节）：单条内容上限 32KB，空白视为非法。
 *
 * <p>068：新增可选 {@code outputSchema}；为空时行为与 26 节完全一致。
 *
 * @param content 用户消息
 * @param outputSchema 期望的结构化输出声明（可空）
 */
public record SendMessageRequest(String content, OutputSchemaRequest outputSchema) {

  /** 26 节既有 1 参构造兼容。 */
  public SendMessageRequest(String content) {
    this(content, null);
  }
}

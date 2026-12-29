package com.qualityos.web.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Agent 最终答复（26 节）：{@code reply} 可能为空字符串，但不会为 null。
 *
 * <p>068：新增可选 {@code structuredOutput}（解析后的 JSON 节点，不是转义字符串）。未声明 Schema 的请求该键**不出现** （{@link
 * JsonInclude.Include#NON_NULL}），因此 26 节的响应体逐字节不变。
 *
 * @param reply 最终答复文本
 * @param structuredOutput 已通过 Schema 校验的解析结果；无结构化输出时为 null（序列化时省略）
 */
public record ReplyView(
    String reply, @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode structuredOutput) {

  /** 26 节既有 1 参构造兼容：无结构化输出。 */
  public ReplyView(String reply) {
    this(reply, null);
  }

  /** 068：带结构化输出的答复视图。 */
  public static ReplyView withStructuredOutput(String reply, JsonNode structuredOutput) {
    return new ReplyView(reply, structuredOutput);
  }
}

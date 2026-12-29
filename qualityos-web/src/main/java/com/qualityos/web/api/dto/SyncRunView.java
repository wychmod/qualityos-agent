package com.qualityos.web.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * 同步运行结果（068）。
 *
 * <p>{@code reply} 保留为纯文本答复（向后兼容既有消费方）；{@code structuredOutput} 是**解析后的 JSON 节点**，不是转义字符串 ——CI
 * 脚本可以直接用 {@code jq '.data.structuredOutput.verdict'} 取值。未声明 Schema 的请求不出现该键。
 *
 * @param status 运行终态（{@code COMPLETED} / {@code FAILED} / ...）
 * @param terminalReason 终态原因；结构化输出失败时为 {@code STRUCTURED_OUTPUT_INVALID}
 * @param reply 最终答复文本（失败时为 null）
 * @param runId 运行标识
 * @param sessionId 会话标识
 * @param structuredOutput 已通过 Schema 校验的解析结果；无结构化输出时省略该键
 * @param errorDetail 失败时的字段路径级原因（已脱敏、有条数上限）；成功时为 null
 */
public record SyncRunView(
    String status,
    String terminalReason,
    String reply,
    String runId,
    String sessionId,
    @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode structuredOutput,
    @JsonInclude(JsonInclude.Include.NON_NULL) List<String> errorDetail) {

  public SyncRunView {
    // 防御性拷贝：错误清单来自内核的不可变表，这里再复制一份，响应视图不持有可被外部改写的引用。
    errorDetail = errorDetail == null ? null : List.copyOf(errorDetail);
  }
}

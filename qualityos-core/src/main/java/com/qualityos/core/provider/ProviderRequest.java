package com.qualityos.core.provider;

import com.qualityos.core.schema.OutputSchemaSpec;
import com.qualityos.core.tool.QualityTool;
import java.util.List;

/**
 * Provider 调用的输入（中立 DTO，不含任何 Spring AI 类型）：兼容单条拍平文本与结构化多角色消息。
 *
 * <p>068：新增可选 {@code outputSchema}。非空时 provider 适配层在支持原生结构化输出的模型上透传 {@code response_format:
 * json_schema}；不支持时由 {@code PromptBuilder} 附加确定性 Schema 指令、由 {@code ReActLoop} 本地校验兜底。
 * 为空时下游逐字节保持既有自由文本行为（FR-007）。
 *
 * @param content 拍平文本（结构化消息优先；两者并存时忽略本字段）
 * @param messages 结构化多角色消息；空表表示沿用 {@code content} 的单条 UserMessage 行为
 * @param availableTools 本次可用工具；空列表 = 无可用工具（恒非 null）
 * @param outputSchema 期望的结构化输出规格；{@code null} = 自由文本（既有行为）
 */
public record ProviderRequest(
    String content,
    List<ChatMessage> messages,
    List<QualityTool> availableTools,
    OutputSchemaSpec outputSchema) {

  public ProviderRequest {
    messages = (messages == null) ? List.of() : List.copyOf(messages);
    availableTools = (availableTools == null) ? List.of() : List.copyOf(availableTools);
  }

  /** 068 之前的三参兼容构造：自由文本。 */
  public ProviderRequest(
      String content, List<ChatMessage> messages, List<QualityTool> availableTools) {
    this(content, messages, availableTools, null);
  }

  /** 向后兼容 16/17/26/27/30 节两参调用方：单条纯文本输入。 */
  public ProviderRequest(String content, List<QualityTool> availableTools) {
    this(content, List.of(), availableTools, null);
  }

  /** 结构化多角色消息工厂（{@code content = null}）。 */
  public static ProviderRequest structured(
      List<ChatMessage> messages, List<QualityTool> availableTools) {
    return new ProviderRequest(null, messages, availableTools, null);
  }

  /** 是否携带结构化消息。 */
  public boolean hasStructuredMessages() {
    return !messages.isEmpty();
  }

  /** 068：是否要求结构化输出。 */
  public boolean hasOutputSchema() {
    return outputSchema != null;
  }

  /** 068：返回替换 {@code outputSchema} 的副本（保持其余字段与不可变集合完全相同）。 */
  public ProviderRequest withOutputSchema(OutputSchemaSpec schema) {
    return new ProviderRequest(content, messages, availableTools, schema);
  }

  /**
   * PRD-Q04：本次请求是否携带任何图片块。
   *
   * <p>能力门禁用它判定「是否需要视觉模型」；只看结构化消息里的 {@link ChatMessage#parts()}，纯文本请求恒为 {@code false}，
   * 因此既有请求的上游调用路径不受影响。
   */
  public boolean hasImages() {
    for (ChatMessage message : messages) {
      if (message.hasImages()) {
        return true;
      }
    }
    return false;
  }
}

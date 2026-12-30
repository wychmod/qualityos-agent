package com.qualityos.tool.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.tool.QualityTool;
import com.qualityos.core.tool.ToolExecutionAttributes;
import com.qualityos.core.tool.ToolResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.util.Map;

/**
 * 把一个 MCP 工具适配成 {@link QualityTool}：注册时三要素直接映射 tools/list 返回， 执行时经 MCP 协议原样转发、结果包成 ToolResult（技术方案
 * §6.4）。
 *
 * <p>调用失败标记可重试——网络抖动类失败值得 ReAct 循环再试一次。
 */
public class McpToolAdapter implements QualityTool {

  /** 执行侧的 JsonNode→Map 转换用本地 Jackson（入参本就是 Jackson 树），与 SDK mapper 无关。 */
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final McpSyncClient client;
  private final McpSchema.Tool tool;
  private final com.qualityos.core.security.SensitiveDataSanitizer sanitizer;

  /** PRD-Q04：MCP 图片内容摄取（可为 null → 图片只留占位文本，不落库）。 */
  private final McpImageIngestor imageIngestor;

  /** 无脱敏器的兼容构造（既有调用方与单测）。 */
  public McpToolAdapter(McpSyncClient client, McpSchema.Tool tool) {
    this(client, tool, null, null, null);
  }

  /** 028：带脱敏器的构造。远端异常与工具错误输出一律先脱敏再返回，确保假凭据不进入模型上下文、SSE 事件或日志。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：McpSyncClient 是 MCP SDK 提供的连接句柄接口，构造注入即依赖注入本就必须持有协作者引用，"
              + "并非把可变内部表示暴露出去（本类无返回该字段的 getter，execute 只在方法栈内使用）；"
              + "连接生命周期由 McpClientService 统一管理，适配器不拥有也不变更它。"
              + "撤销条件：一旦本类新增暴露 client 的 getter，或对其做原地可变配置，须重新评估并移除本抑制。")
  public McpToolAdapter(
      McpSyncClient client,
      McpSchema.Tool tool,
      com.qualityos.core.security.SensitiveDataSanitizer sanitizer) {
    this(client, tool, sanitizer, null, null);
  }

  /**
   * PRD-Q04：带受管媒体入库能力的构造。
   *
   * @param mediaStore 受管媒体存储（null → 图片内容只留占位文本）
   * @param validator 安全校验器（与 {@code mediaStore} 成对装配）
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报（同三参构造）：McpSyncClient 是 MCP SDK 提供的连接句柄接口，注入即依赖注入本就必须持有协作者引用；"
              + "MediaStore / MediaSecurityValidator 同样只被 McpImageIngestor 只读调用。本类无暴露它们的 getter，"
              + "连接生命周期由 McpClientService 统一管理。撤销条件：新增暴露这些字段的 getter 或做原地可变配置。")
  public McpToolAdapter(
      McpSyncClient client,
      McpSchema.Tool tool,
      com.qualityos.core.security.SensitiveDataSanitizer sanitizer,
      com.qualityos.core.media.MediaStore mediaStore,
      com.qualityos.core.media.MediaSecurityValidator validator) {
    this.client = client;
    this.tool = tool;
    this.sanitizer = sanitizer;
    this.imageIngestor = new McpImageIngestor(mediaStore, validator);
  }

  @Override
  public String getName() {
    return tool.name();
  }

  @Override
  public String getDescription() {
    return tool.description();
  }

  @Override
  public ToolExecutionAttributes executionAttributes() {
    McpSchema.ToolAnnotations annotations = tool.annotations();
    if (annotations == null) {
      return ToolExecutionAttributes.DEFAULT_UNKNOWN;
    }
    if (readOnlySerial(annotations)) {
      return ToolExecutionAttributes.READ_ONLY_SERIAL;
    }
    return ToolExecutionAttributes.DEFAULT_UNKNOWN;
  }

  private static boolean readOnlySerial(McpSchema.ToolAnnotations annotations) {
    if (!Boolean.TRUE.equals(annotations.readOnlyHint())) {
      return false;
    }
    return !Boolean.TRUE.equals(annotations.destructiveHint());
  }

  @Override
  public String getInputSchema() {
    try {
      return McpJsonDefaults.getMapper().writeValueAsString(tool.inputSchema());
    } catch (IOException e) {
      throw new IllegalStateException("MCP 工具 inputSchema 序列化失败: " + tool.name(), e);
    }
  }

  @Override
  public ToolResult execute(JsonNode input) {
    Map<String, Object> args =
        input == null
            ? Map.of()
            : MAPPER.convertValue(input, new TypeReference<Map<String, Object>>() {});
    McpSchema.CallToolResult result;
    try {
      result = client.callTool(new McpSchema.CallToolRequest(tool.name(), args));
    } catch (RuntimeException transportFailure) {
      return ToolResult.failure("MCP 调用失败: " + sanitize(transportFailure.getMessage()), true);
    }
    McpImageIngestor.IngestResult ingested = imageIngestor.ingest(result.content());
    String content = sanitize(String.join("\n", ingested.lines()));
    if (Boolean.TRUE.equals(result.isError())) {
      return ToolResult.failure("MCP 调用失败: " + content, true);
    }
    return ToolResult.success(content, ingested.attachments());
  }

  /** 028：错误与输出统一脱敏（远端可能在错误体里回显请求头）。 */
  private String sanitize(String raw) {
    if (sanitizer == null || raw == null) {
      return raw == null ? "" : raw;
    }
    return sanitizer.sanitize(raw).text();
  }
}

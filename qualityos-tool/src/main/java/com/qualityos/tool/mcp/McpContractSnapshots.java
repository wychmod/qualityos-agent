package com.qualityos.tool.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.mcp.McpServerDefinition;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 把已连接的 MCP 工具列表收成契约快照。 */
public final class McpContractSnapshots {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final Set<String> IMAGE_KEYS =
      Set.of("contentMediaType", "mimeType", "mimeTypes", "outputMimeTypes");

  private static final String IMAGE_PREFIX = "image/";

  private McpContractSnapshots() {}

  public static McpContractServer from(McpServerDefinition definition, List<McpSchema.Tool> tools) {
    List<McpContractTool> mapped = new ArrayList<>();
    if (tools != null) {
      for (McpSchema.Tool tool : tools) {
        mapped.add(toTool(tool));
      }
    }
    return new McpContractServer(
        definition.name(), definition.credentialRef(), definition.env(), mapped);
  }

  private static McpContractTool toTool(McpSchema.Tool tool) {
    String schema = schemaJson(tool);
    McpSchema.ToolAnnotations annotations = tool.annotations();
    Boolean readOnly = annotations == null ? null : annotations.readOnlyHint();
    Boolean destructive = annotations == null ? null : annotations.destructiveHint();
    Boolean idempotent = annotations == null ? null : annotations.idempotentHint();
    return new McpContractTool(
        tool.name(),
        schema,
        readOnly,
        destructive,
        idempotent,
        errorCodes(schema),
        imageMimes(schema));
  }

  private static String schemaJson(McpSchema.Tool tool) {
    try {
      return McpJsonDefaults.getMapper().writeValueAsString(tool.inputSchema());
    } catch (IOException | RuntimeException ex) {
      return "";
    }
  }

  private static List<String> errorCodes(String schema) {
    JsonNode node = parseSchema(schema);
    if (node == null) {
      return null;
    }
    JsonNode codes = node.path("properties").path("errorCode").path("enum");
    if (!codes.isArray()) {
      return null;
    }
    List<String> values = new ArrayList<>();
    for (JsonNode code : codes) {
      values.add(code.asText());
    }
    return List.copyOf(values);
  }

  /**
   * 只读取 Schema 中显式的 MIME 声明（{@code contentMediaType}/{@code mimeType}/{@code mimeTypes}/ {@code
   * outputMimeTypes}），不再用正则扫整段文本——避免描述文字里的 {@code image/gif} 被误判成工具输出类型。
   */
  private static List<String> imageMimes(String schema) {
    JsonNode node = parseSchema(schema);
    if (node == null) {
      return null;
    }
    List<String> found = new ArrayList<>();
    collectImageMimes(node, found);
    return found.isEmpty() ? null : List.copyOf(found);
  }

  private static JsonNode parseSchema(String schema) {
    if (schema == null || schema.isBlank()) {
      return null;
    }
    try {
      return MAPPER.readTree(schema);
    } catch (JsonProcessingException ex) {
      return null;
    }
  }

  private static void collectImageMimes(JsonNode node, List<String> found) {
    if (node == null) {
      return;
    }
    if (node.isObject()) {
      var fields = node.fields();
      while (fields.hasNext()) {
        var entry = fields.next();
        if (IMAGE_KEYS.contains(entry.getKey())) {
          addMimes(entry.getValue(), found);
        }
        collectImageMimes(entry.getValue(), found);
      }
    } else if (node.isArray()) {
      for (JsonNode item : node) {
        collectImageMimes(item, found);
      }
    }
  }

  private static void addMimes(JsonNode value, List<String> found) {
    if (value == null) {
      return;
    }
    if (value.isTextual()) {
      String mime = value.asText();
      if (mime.startsWith(IMAGE_PREFIX) && !found.contains(mime)) {
        found.add(mime);
      }
    } else if (value.isArray()) {
      for (JsonNode item : value) {
        addMimes(item, found);
      }
    }
  }
}

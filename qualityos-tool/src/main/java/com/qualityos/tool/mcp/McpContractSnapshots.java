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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 把已连接的 MCP 工具列表收成契约快照。 */
public final class McpContractSnapshots {

  private static final Pattern IMAGE_MIME = Pattern.compile("image/[a-z0-9.+-]+");

  private static final ObjectMapper MAPPER = new ObjectMapper();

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
    if (schema == null || schema.isBlank()) {
      return null;
    }
    try {
      JsonNode node = MAPPER.readTree(schema);
      JsonNode codes = node.path("properties").path("errorCode").path("enum");
      if (!codes.isArray()) {
        return null;
      }
      List<String> values = new ArrayList<>();
      for (JsonNode code : codes) {
        values.add(code.asText());
      }
      return List.copyOf(values);
    } catch (JsonProcessingException ex) {
      return null;
    }
  }

  private static List<String> imageMimes(String schema) {
    if (schema == null || schema.isBlank()) {
      return null;
    }
    Matcher matcher = IMAGE_MIME.matcher(schema);
    List<String> found = new ArrayList<>();
    while (matcher.find()) {
      found.add(matcher.group());
    }
    if (found.isEmpty()) {
      return null;
    }
    return List.copyOf(found);
  }
}

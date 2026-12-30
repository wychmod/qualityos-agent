package com.qualityos.tool.mcp;

import java.util.List;

/** 待校验的一个 MCP 工具。错误码和图片类型缺省表示这次不探测它们。 */
public record McpContractTool(
    String name,
    String inputSchemaJson,
    Boolean readOnlyHint,
    Boolean destructiveHint,
    Boolean idempotentHint,
    List<String> errorCodes,
    List<String> imageMimeTypes) {

  public McpContractTool {
    errorCodes = errorCodes == null ? null : List.copyOf(errorCodes);
    imageMimeTypes = imageMimeTypes == null ? null : List.copyOf(imageMimeTypes);
  }
}

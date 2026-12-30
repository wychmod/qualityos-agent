package com.qualityos.tool.mcp;

import java.util.List;
import java.util.Map;

/** 一次校验的服务快照。凭据只允许 {@code env:} 或 {@code config:} 引用。 */
public record McpContractServer(
    String name, String credentialRef, Map<String, String> env, List<McpContractTool> tools) {

  public McpContractServer {
    env = env == null ? Map.of() : Map.copyOf(env);
    tools = tools == null ? List.of() : List.copyOf(tools);
  }
}

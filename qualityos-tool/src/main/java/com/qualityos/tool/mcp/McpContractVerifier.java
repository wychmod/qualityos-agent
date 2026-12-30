package com.qualityos.tool.mcp;

import com.qualityos.core.mcp.McpServerDefinition;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Optional;

/** 对一个已注册的 MCP 服务做契约校验。未知服务和未连接由调用方映射退出码。 */
public final class McpContractVerifier {

  public McpContractReport verify(McpClientService clients, String serverName) {
    return verify(clients, serverName, null, null);
  }

  public McpContractReport verify(
      McpClientService clients, String serverName, String projectId, String env) {
    ProjectContext scope = ProjectContext.ofOrDefault(projectId, env);
    try (ProjectContextHolder.Scope ignored = ProjectContextHolder.open(scope)) {
      Optional<McpServerDefinition> definition = clients.findDefinition(serverName);
      if (definition.isEmpty() || !definition.get().isVisibleIn(scope)) {
        throw new IllegalArgumentException("未知 MCP 服务");
      }
      List<McpSchema.Tool> tools = clients.listTools(serverName);
      return new McpContractHarness().verify(McpContractSnapshots.from(definition.get(), tools));
    }
  }
}

package com.qualityos.tool.mcp;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.tool.ToolRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** McpClientService 的回归测试：失联不拖垮启动（课件骨架断言逐条对齐）。全程 mock，不真起子进程。 */
class McpClientServiceTest {

  @TempDir Path dir;

  @Test
  @DisplayName("好 server 注册、坏 server 只 WARN 不拖垮（connectAll 不抛）")
  void goodServerRegisters_badServerOnlyWarns() throws IOException {
    Path file = dir.resolve("mcp_servers.yaml");
    Files.writeString(
        file,
        """
        servers:
          - name: good
            transport: stdio
            command: good-server
          - name: bad
            transport: stdio
            command: bad-server
        """);
    McpConfigLoader loader = new McpConfigLoader(file);

    McpSyncClient good = mock(McpSyncClient.class);
    McpSchema.Tool goodTool =
        McpSchema.Tool.builder()
            .name("good_mcp_tool")
            .description("好工具")
            .inputSchema(McpJsonDefaults.getMapper(), "{\"type\":\"object\"}")
            .build();
    when(good.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(goodTool), null));
    McpSyncClient bad = mock(McpSyncClient.class);
    doThrow(new RuntimeException("refused")).when(bad).initialize();

    McpClientService service =
        new McpClientService(loader, config -> "good".equals(config.name()) ? good : bad);
    ToolRegistry registry = new ToolRegistry();

    assertDoesNotThrow(() -> service.connectAll(registry));

    assertTrue(registry.contains("good_mcp_tool"), "好 server 的工具必须注册");
    assertFalse(registry.contains("bad_mcp_tool"), "坏 server 的工具不得注册");
  }

  @Test
  @DisplayName("D6：listTools 返回已连接服务工具，未知/未连接给出可区分异常")
  void listToolsKnownUnknownAndDisconnected() throws IOException {
    Path file = dir.resolve("mcp_list.yaml");
    Files.writeString(
        file,
        """
        servers:
          - name: good
            transport: stdio
            command: good-server
          - name: off
            transport: stdio
            command: off-server
        """);
    McpConfigLoader loader = new McpConfigLoader(file);
    McpSyncClient good = mock(McpSyncClient.class);
    McpSchema.Tool tool =
        McpSchema.Tool.builder()
            .name("case.search_cases")
            .description("搜索用例")
            .inputSchema(McpJsonDefaults.getMapper(), "{\"type\":\"object\"}")
            .build();
    when(good.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(tool), null));
    McpSyncClient off = mock(McpSyncClient.class);
    doThrow(new RuntimeException("refused")).when(off).initialize();
    McpClientService service =
        new McpClientService(loader, config -> "good".equals(config.name()) ? good : off);
    service.connectAll(new ToolRegistry());

    assertTrue(
        service.listTools("good").stream().anyMatch(t -> "case.search_cases".equals(t.name())));
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalArgumentException.class, () -> service.listTools("missing"));
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalArgumentException.class, () -> service.listTools("off"));
  }

  @Test
  @DisplayName("D7：stdio env 支持 config: 引用并在连接前解析，不把字面量传给子进程")
  void stdioEnvReferenceResolvedBeforeConnect() throws IOException {
    System.setProperty("qualityos.mcp.test.path", "/tmp/browsers");
    try {
      Path file = dir.resolve("mcp_env.yaml");
      Files.writeString(
          file,
          """
          servers:
            - name: playwright
              transport: stdio
              command: playwright-server
              env:
                PLAYWRIGHT_BROWSERS_PATH: config:qualityos.mcp.test.path
                PLAIN: literal
          """);
      java.util.concurrent.atomic.AtomicReference<McpServerConfig> captured =
          new java.util.concurrent.atomic.AtomicReference<>();
      McpSyncClient client = mock(McpSyncClient.class);
      when(client.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(), null));
      McpClientService service =
          new McpClientService(
              new McpConfigLoader(file),
              config -> {
                captured.set(config);
                return client;
              });
      service.connectAll(new ToolRegistry());

      org.junit.jupiter.api.Assertions.assertEquals(
          "/tmp/browsers", captured.get().env().get("PLAYWRIGHT_BROWSERS_PATH"));
      org.junit.jupiter.api.Assertions.assertEquals("literal", captured.get().env().get("PLAIN"));
    } finally {
      System.clearProperty("qualityos.mcp.test.path");
    }
  }
}

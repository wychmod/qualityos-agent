package com.qualityos.boot.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.schema.QaSchemaCatalog;
import com.qualityos.core.schema.StructuredOutputValidator;
import com.qualityos.tool.mcp.McpContractHarness;
import com.qualityos.tool.mcp.McpContractReport;
import com.qualityos.tool.mcp.McpContractServer;
import com.qualityos.tool.mcp.McpContractTool;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-Q09-06：Playwright 风格夹具，不启动浏览器。 */
class PlaywrightMcpBenchmarkTest {

  private static final String CASES =
      "{\"suiteName\":\"ui-explore\",\"cases\":[{\"id\":\"UI-1\",\"title\":\"open\","
          + "\"priority\":\"P1\",\"preconditions\":[],\"steps\":[{\"stepNo\":1,\"action\":\"open\","
          + "\"expectedAssertion\":\"page visible\"}],\"tags\":[\"ui\"]}]}";

  @Test
  @DisplayName("TC-Q09-06 真实走 McpClientService 连接/工具发现，再验证 png、UI-Explore-Gen 与结构化用例")
  void playwrightFixtureReachesStructuredCases(
      @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
    java.nio.file.Path yaml = dir.resolve("mcp.yaml");
    java.nio.file.Files.writeString(
        yaml,
        """
        servers:
          - name: playwright
            transport: stdio
            command: playwright-server
        """);
    io.modelcontextprotocol.client.McpSyncClient client =
        org.mockito.Mockito.mock(io.modelcontextprotocol.client.McpSyncClient.class);
    io.modelcontextprotocol.spec.McpSchema.Tool mcpTool =
        io.modelcontextprotocol.spec.McpSchema.Tool.builder()
            .name("ui.capture_screenshot")
            .description("截图")
            .inputSchema(
                io.modelcontextprotocol.json.McpJsonDefaults.getMapper(),
                "{\"type\":\"object\",\"properties\":{\"url\":{\"type\":\"string\"},"
                    + "\"shot\":{\"type\":\"string\",\"contentMediaType\":\"image/png\"}}}")
            .annotations(
                new io.modelcontextprotocol.spec.McpSchema.ToolAnnotations(
                    "截图", true, false, true, false, null))
            .build();
    org.mockito.Mockito.when(client.listTools())
        .thenReturn(
            new io.modelcontextprotocol.spec.McpSchema.ListToolsResult(List.of(mcpTool), null));
    com.qualityos.tool.ToolRegistry registry = new com.qualityos.tool.ToolRegistry();
    com.qualityos.tool.mcp.McpClientService service =
        new com.qualityos.tool.mcp.McpClientService(
            new com.qualityos.tool.mcp.McpConfigLoader(yaml), config -> client);
    service.connectAll(registry);

    assertThat(registry.contains("ui.capture_screenshot")).isTrue();
    assertThat(service.listTools("playwright"))
        .extracting(io.modelcontextprotocol.spec.McpSchema.Tool::name)
        .containsExactly("ui.capture_screenshot");
    assertThat(registry.find("ui.capture_screenshot").executionAttributes())
        .isEqualTo(com.qualityos.core.tool.ToolExecutionAttributes.DEFAULT_UNKNOWN);
    McpContractServer discovered =
        com.qualityos.tool.mcp.McpContractSnapshots.from(
            service.findDefinition("playwright").orElseThrow(), service.listTools("playwright"));
    McpContractReport report = new McpContractHarness().verify(discovered);
    assertThat(report.exitCode()).isZero();

    McpContractTool gif =
        new McpContractTool(
            "ui.capture_screenshot",
            "{\"type\":\"object\"}",
            true,
            false,
            true,
            null,
            List.of("image/gif"));
    assertThat(
            new McpContractHarness()
                .verify(new McpContractServer("playwright", null, java.util.Map.of(), List.of(gif)))
                .exitCode())
        .isEqualTo(1);

    String workflow;
    try (InputStream input = resource()) {
      assertThat(input).isNotNull();
      workflow = new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
    assertThat(workflow).contains("name: UI-Explore-Gen").contains("qa.test_cases.v1");
    assertThat(
            StructuredOutputValidator.shared()
                .validate(QaSchemaCatalog.shared().resolve("qa.test_cases.v1"), CASES)
                .valid())
        .isTrue();
  }

  private static InputStream resource() {
    return PlaywrightMcpBenchmarkTest.class.getResourceAsStream(
        "/workflows/builtin/UI-Explore-Gen.yaml");
  }
}

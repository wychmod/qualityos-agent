package com.qualityos.tool.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TC-Q09-05：合规工具退出 0，违规工具列出规则且退出码非 0。 */
class McpContractHarnessTest {

  private final McpContractHarness harness = new McpContractHarness();

  @Test
  @DisplayName("合规 case 工具与 env: 凭据得到 PASS")
  void compliantServerPasses() {
    McpContractReport report =
        harness.verify(
            server(compliant(), Map.of("GITHUB_TOKEN", "env:GITHUB_TOKEN"), "env:GITHUB_TOKEN"));

    assertThat(report.status()).isEqualTo("PASS");
    assertThat(report.violations()).isEmpty();
    assertThat(report.exitCode()).isZero();
  }

  @Test
  @DisplayName("D12：null 服务快照必须 FAIL，不能空违规 PASS")
  void nullServerIsRejected() {
    McpContractReport report = harness.verify(null);
    assertThat(report.status()).isEqualTo("FAIL");
    assertThat(report.exitCode()).isEqualTo(McpVerifyExitCode.FAIL.code());
    assertThat(report.violations()).extracting(McpContractViolation::ruleId).contains("SERVER");
  }

  @Test
  @DisplayName("D12：描述文本里的 image/gif 不误判为图片输出 MIME")
  void imageMimeRegexOnlyReadsExplicitSchemaKeys() {
    String schema =
        "{\"type\":\"object\",\"description\":\"不要返回 image/gif 文本\","
            + "\"properties\":{\"shot\":{\"type\":\"string\",\"contentMediaType\":\"image/png\"}}}";
    com.qualityos.core.mcp.McpServerDefinition definition =
        new com.qualityos.core.mcp.McpServerDefinition(
            "playwright",
            com.qualityos.core.mcp.McpTransportType.STDIO,
            true,
            "npx",
            java.util.Map.of(),
            null,
            null,
            "Authorization",
            "Bearer",
            1000,
            1000,
            com.qualityos.core.mcp.McpServerSource.DATABASE,
            null,
            null,
            null,
            "default",
            "local");
    com.qualityos.tool.mcp.McpContractServer snapshot =
        McpContractSnapshots.from(
            definition,
            List.of(
                io.modelcontextprotocol.spec.McpSchema.Tool.builder()
                    .name("ui.capture_screenshot")
                    .description("截图")
                    .inputSchema(io.modelcontextprotocol.json.McpJsonDefaults.getMapper(), schema)
                    .annotations(
                        new io.modelcontextprotocol.spec.McpSchema.ToolAnnotations(
                            "截图", true, false, true, false, null))
                    .build()));
    assertThat(snapshot.tools().get(0).imageMimeTypes()).containsExactly("image/png");
  }

  @Test
  @DisplayName("坏名字、缺注解、明文凭据、非法错误码和图片类型都被点名")
  void brokenServerListsViolations() {
    McpContractTool broken =
        new McpContractTool(
            "Case.Search",
            "not-json",
            null,
            null,
            null,
            List.of("STACK_TRACE"),
            List.of("image/gif"));
    McpContractReport report =
        harness.verify(
            new McpContractServer(
                "broken", "ghp_plaintext", Map.of("API_TOKEN", "sk-live"), List.of(broken)));

    assertThat(report.status()).isEqualTo("FAIL");
    assertThat(report.exitCode()).isEqualTo(McpVerifyExitCode.FAIL.code());
    assertThat(report.violations())
        .extracting(McpContractViolation::ruleId)
        .contains(
            "TOOL_NAME", "CREDENTIAL", "INPUT_SCHEMA", "ANNOTATIONS", "ERROR_CODE", "IMAGE_MIME");
  }

  private static McpContractServer server(
      McpContractTool tool, Map<String, String> env, String credentialRef) {
    return new McpContractServer("playwright", credentialRef, env, List.of(tool));
  }

  private static McpContractTool compliant() {
    return new McpContractTool(
        "case.search_cases",
        "{\"type\":\"object\",\"properties\":{\"q\":{\"type\":\"string\"}}}",
        true,
        false,
        true,
        List.of("INVALID_PARAM"),
        List.of("image/png"));
  }
}

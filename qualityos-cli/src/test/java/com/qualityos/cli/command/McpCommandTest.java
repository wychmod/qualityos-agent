package com.qualityos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.cli.QualityOsCli;
import com.qualityos.tool.mcp.McpContractReport;
import com.qualityos.tool.mcp.McpContractViolation;
import com.qualityos.tool.mcp.McpVerifyExitCode;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** {@code mcp verify} 的退出码。不启动 Spring。 */
class McpCommandTest {

  @Test
  @DisplayName("主命令注册 mcp verify")
  void cliRegistersMcpVerify() {
    CommandLine cli = new CommandLine(new QualityOsCli());
    assertThat(cli.getSubcommands()).containsKey("mcp");
    assertThat(cli.getSubcommands().get("mcp").getSubcommands()).containsKey("verify");
  }

  @Test
  @DisplayName("无违规退出 0，有违规退出 1")
  void passAndFail() {
    Execution pass =
        execute(
            server -> new McpContractReport(server, "PASS", List.of()), "--server", "playwright");
    assertThat(pass.exitCode()).isEqualTo(McpVerifyExitCode.PASS.code());
    Execution fail =
        execute(
            server ->
                new McpContractReport(
                    server,
                    "FAIL",
                    List.of(new McpContractViolation("TOOL_NAME", "Bad", "bad", "rename"))),
            "--server",
            "broken");
    assertThat(fail.exitCode()).isEqualTo(McpVerifyExitCode.FAIL.code());
    assertThat(fail.stdout()).contains("TOOL_NAME");
  }

  @Test
  @DisplayName("未知服务退出 2，未连接退出 3")
  void unknownAndDisconnected() {
    Execution unknown =
        execute(
            server -> {
              throw new IllegalArgumentException("未知 MCP 服务");
            },
            "--server",
            "missing");
    assertThat(unknown.exitCode()).isEqualTo(McpVerifyExitCode.INPUT_ERROR.code());
    Execution down =
        execute(
            server -> {
              throw new IllegalStateException("MCP 服务未连接");
            },
            "--server",
            "down");
    assertThat(down.exitCode()).isEqualTo(McpVerifyExitCode.CONNECT_ERROR.code());
  }

  private static Execution execute(McpCommand.McpVerifier verifier, String... args) {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    CommandLine line = new CommandLine(new McpCommand.Verify(verifier));
    line.setOut(new PrintWriter(stdout, true, StandardCharsets.UTF_8));
    line.setErr(new PrintWriter(stderr, true, StandardCharsets.UTF_8));
    int exitCode = line.execute(args);
    return new Execution(
        exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
  }

  private record Execution(int exitCode, String stdout, String stderr) {}
}

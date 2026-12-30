package com.qualityos.cli.command;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.cli.QualityOsRuntime;
import com.qualityos.core.run.SingleRunError;
import com.qualityos.tool.mcp.McpClientService;
import com.qualityos.tool.mcp.McpContractReport;
import com.qualityos.tool.mcp.McpContractVerifier;
import com.qualityos.tool.mcp.McpVerifyExitCode;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** {@code qos-agent mcp verify}。测试注入校验口，不启动 Spring。 */
@Command(
    name = "mcp",
    description = "校验 QA MCP 契约",
    mixinStandardHelpOptions = true,
    subcommands = {McpCommand.Verify.class})
public class McpCommand implements Runnable {

  static final String LOG_TARGET_PROPERTY = "QUALITYOS_LOG_TARGET";

  private static final String UNATTENDED_PROPERTY = "qualityos.interaction.unattended";

  @Override
  public void run() {
    new CommandLine(this).usage(System.out);
  }

  static McpContractReport verifyWithSpring(String serverName, String projectId, String env) {
    String previous = System.getProperty(LOG_TARGET_PROPERTY);
    System.setProperty(LOG_TARGET_PROPERTY, "System.err");
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(QualityOsRuntime.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .registerShutdownHook(false)
            .properties(UNATTENDED_PROPERTY + "=true")
            .run()) {
      return new McpContractVerifier()
          .verify(context.getBean(McpClientService.class), serverName, projectId, env);
    } finally {
      if (previous == null) {
        System.clearProperty(LOG_TARGET_PROPERTY);
      } else {
        System.setProperty(LOG_TARGET_PROPERTY, previous);
      }
    }
  }

  /** {@code mcp verify --server <name>}。 */
  @Command(name = "verify", description = "校验一个 MCP 服务是否符合 14 域契约", mixinStandardHelpOptions = true)
  public static class Verify implements Callable<Integer> {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String OUTPUT_JSON = "json";

    @Option(names = "--server", description = "MCP 服务名")
    String server;

    @Option(names = "--project", description = "项目标识")
    String project;

    @Option(names = "--env", description = "环境标识")
    String env;

    @Option(names = "--output", defaultValue = "json", description = "输出模式，只接受 json")
    String output;

    @Spec CommandSpec spec;

    private final McpVerifier verifier;

    public Verify() {
      this(McpCommand::verifyWithSpring);
    }

    public Verify(McpVerifier verifier) {
      this.verifier = verifier == null ? McpCommand::verifyWithSpring : verifier;
    }

    @Override
    public Integer call() {
      SingleRunError scopeError = RunCommand.validateProjectScopeStageA(project, env);
      if (scopeError != null) {
        return reject(scopeError.message());
      }
      if (!OUTPUT_JSON.equals(output)) {
        return reject("mcp verify: --output 只接受 json");
      }
      if (server == null || server.isBlank()) {
        return reject("mcp verify: 缺少 --server");
      }
      com.qualityos.core.project.ProjectContext scope =
          com.qualityos.core.project.ProjectContext.ofOrDefault(
              project == null || project.isBlank() ? null : project.trim(),
              env == null || env.isBlank() ? null : env.trim());
      McpContractReport report;
      try {
        report = verifier.verify(server.trim(), scope.projectId(), scope.env());
      } catch (IllegalArgumentException ex) {
        return reject(ex.getMessage());
      } catch (IllegalStateException ex) {
        return connect(ex.getMessage());
      } catch (RuntimeException ex) {
        return connect(ex.getMessage());
      }
      if (report == null) {
        return connect("mcp verify: 没有报告");
      }
      try {
        PrintWriter writer = out();
        writer.println(MAPPER.writeValueAsString(report));
        writer.flush();
      } catch (JsonProcessingException ex) {
        return connect(ex.getMessage());
      }
      return report.exitCode();
    }

    private Integer reject(String message) {
      err().println(safe(message));
      return McpVerifyExitCode.INPUT_ERROR.code();
    }

    private Integer connect(String message) {
      err().println(safe(message));
      return McpVerifyExitCode.CONNECT_ERROR.code();
    }

    private PrintWriter out() {
      if (spec == null) {
        return new PrintWriter(System.out, true, StandardCharsets.UTF_8);
      }
      return spec.commandLine().getOut();
    }

    private PrintWriter err() {
      if (spec == null) {
        return new PrintWriter(System.err, true, StandardCharsets.UTF_8);
      }
      return spec.commandLine().getErr();
    }

    private static String safe(String value) {
      return value == null ? "" : value.replaceAll("[\r\n]", "_");
    }
  }

  /** 可替换的校验口。 */
  @FunctionalInterface
  public interface McpVerifier {
    McpContractReport verify(String serverName, String projectId, String env);
  }
}

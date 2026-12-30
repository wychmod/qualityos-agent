package com.qualityos.cli.command;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.cli.QualityOsRuntime;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.run.SingleRunError;
import com.qualityos.core.workflow.WorkflowEngine;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNotFoundException;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowValidationException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * {@code qos-agent workflow run}：同步启动一个确定性工作流，并把结果 JSON 只写到 stdout。
 *
 * <p>生产路径自启动 {@link QualityOsRuntime}（Web 关闭）。测试注入 {@link WorkflowRunner}，不启动 Spring。
 */
@Command(
    name = "workflow",
    description = "运行确定性 QA 工作流",
    mixinStandardHelpOptions = true,
    subcommands = {WorkflowCommand.Run.class})
public class WorkflowCommand implements Runnable {

  static final String LOG_TARGET_PROPERTY = "QUALITYOS_LOG_TARGET";

  private static final String LOG_TARGET_STDERR = "System.err";

  private static final String UNATTENDED_PROPERTY = "qualityos.interaction.unattended";

  private static final String OUTPUT_JSON = "json";

  private static final String OUTPUT_REJECTED = "workflow: --output 只接受 json";

  private static final String VARS_REJECTED = "workflow: --vars 必须是 JSON 对象";

  private static final String NAME_REQUIRED = "workflow: 缺少工作流名称";

  private static final String EMPTY_RESULT = "workflow: 引擎没有返回运行";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** 可替换的执行口。测试注入脚本化实现，生产实现启动 Spring。 */
  @FunctionalInterface
  interface WorkflowRunner {
    WorkflowRunDetail start(WorkflowStartRequest request);
  }

  @Override
  public void run() {
    new CommandLine(this).usage(System.out);
  }

  static WorkflowRunDetail startWithSpring(WorkflowStartRequest request) {
    String previous = System.getProperty(LOG_TARGET_PROPERTY);
    System.setProperty(LOG_TARGET_PROPERTY, LOG_TARGET_STDERR);
    try (ConfigurableApplicationContext context = springContext()) {
      return context.getBean(WorkflowEngine.class).start(request);
    } finally {
      restoreProperty(previous);
    }
  }

  private static ConfigurableApplicationContext springContext() {
    return new SpringApplicationBuilder(QualityOsRuntime.class)
        .web(WebApplicationType.NONE)
        .bannerMode(Banner.Mode.OFF)
        .logStartupInfo(false)
        .registerShutdownHook(false)
        .properties(UNATTENDED_PROPERTY + "=true")
        .run();
  }

  private static void restoreProperty(String previous) {
    if (previous == null) {
      System.clearProperty(LOG_TARGET_PROPERTY);
    } else {
      System.setProperty(LOG_TARGET_PROPERTY, previous);
    }
  }

  private static String safe(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }

  /** {@code workflow run <name>}。 */
  @Command(
      name = "run",
      description = "同步运行一个工作流，并在 stdout 输出 JSON",
      mixinStandardHelpOptions = true)
  public static class Run implements Callable<Integer> {

    @Parameters(index = "0", arity = "1", description = "工作流名称")
    String name;

    @Option(names = "--vars", description = "JSON 对象形式的启动变量")
    String vars;

    @Option(names = "--project", description = "项目标识")
    String project;

    @Option(names = "--env", description = "环境标识")
    String env;

    @Option(names = "--output", defaultValue = "json", description = "输出模式，只接受 json")
    String output;

    @Spec CommandSpec spec;

    private final WorkflowRunner runner;

    /** 生产构造：执行时启动 Spring。 */
    public Run() {
      this(WorkflowCommand::startWithSpring);
    }

    Run(WorkflowRunner runner) {
      this.runner = runner == null ? WorkflowCommand::startWithSpring : runner;
    }

    @Override
    public Integer call() {
      SingleRunError scopeError = RunCommand.validateProjectScopeStageA(project, env);
      if (scopeError != null) {
        return reject(scopeError.message());
      }
      if (!OUTPUT_JSON.equals(output)) {
        return reject(OUTPUT_REJECTED);
      }
      String varsJson = readVars();
      if (varsJson == null) {
        return reject(VARS_REJECTED);
      }
      if (name == null || name.isBlank()) {
        return reject(NAME_REQUIRED);
      }
      ProjectContext scope = ProjectContext.ofOrDefault(blankToNull(project), blankToNull(env));
      WorkflowStartRequest request =
          new WorkflowStartRequest(
              scope.projectId(), scope.env(), name.trim(), varsJson, null, null, null, false, null);
      WorkflowRunDetail detail;
      try (ProjectContextHolder.Scope ignored = ProjectContextHolder.open(scope)) {
        detail = runner.start(request);
      } catch (WorkflowNotFoundException ex) {
        return reject(ex.getMessage());
      } catch (WorkflowValidationException ex) {
        return reject(ex.getMessage());
      } catch (RuntimeException ex) {
        return fail(ex.getMessage());
      }
      if (detail == null) {
        return fail(EMPTY_RESULT);
      }
      if (detail.run() == null) {
        return fail(EMPTY_RESULT);
      }
      try {
        PrintWriter writer = out();
        writer.println(MAPPER.writeValueAsString(WorkflowCliView.from(detail)));
        writer.flush();
      } catch (JsonProcessingException ex) {
        return fail(ex.getMessage());
      }
      return WorkflowExitCode.of(detail.run().status());
    }

    private String readVars() {
      String source = vars == null || vars.isBlank() ? "{}" : vars;
      try {
        JsonNode node = MAPPER.readTree(source);
        if (node == null || !node.isObject()) {
          return null;
        }
        return MAPPER.writeValueAsString(node);
      } catch (JsonProcessingException ex) {
        return null;
      }
    }

    private Integer reject(String message) {
      err().println(safe(message));
      return WorkflowExitCode.INPUT_ERROR;
    }

    private Integer fail(String message) {
      err().println(safe(message));
      return WorkflowExitCode.FAILED;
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

    private static String blankToNull(String value) {
      if (value == null || value.isBlank()) {
        return null;
      }
      return value;
    }
  }

  /** stdout 上的纯 JSON。节点视图不带时间戳，避免 stdout 依赖 Jackson 日期模块。 */
  record WorkflowCliView(
      String workflowRunId,
      String status,
      String workflowName,
      String projectId,
      String env,
      String traceId,
      String outputJson,
      int promptTokens,
      int completionTokens,
      int cacheReadTokens,
      List<NodeView> nodeExecutions) {

    static WorkflowCliView from(WorkflowRunDetail detail) {
      WorkflowRun run = detail.run();
      return new WorkflowCliView(
          run.workflowRunId(),
          run.status().name(),
          run.workflowName(),
          run.projectId(),
          run.env(),
          run.traceId(),
          run.outputJson(),
          run.promptTokens(),
          run.completionTokens(),
          run.cacheReadTokens(),
          nodesOf(detail.nodeExecutions()));
    }

    private static List<NodeView> nodesOf(List<WorkflowNodeExecution> nodes) {
      if (nodes == null || nodes.isEmpty()) {
        return List.of();
      }
      List<NodeView> copied = new ArrayList<>(nodes.size());
      for (WorkflowNodeExecution node : nodes) {
        copied.add(NodeView.from(node));
      }
      return List.copyOf(copied);
    }
  }

  record NodeView(
      String executionId,
      String nodeId,
      String nodeType,
      int attempt,
      String status,
      String childRunId,
      String errorMessage,
      long durationMs) {

    static NodeView from(WorkflowNodeExecution node) {
      String type = node.nodeType() == null ? "" : node.nodeType().name();
      String status = node.status() == null ? "" : node.status().name();
      return new NodeView(
          node.executionId(),
          node.nodeId(),
          type,
          node.attempt(),
          status,
          node.childRunId(),
          node.errorMessage(),
          node.durationMs());
    }
  }
}

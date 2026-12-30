package com.qualityos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.cli.QualityOsCli;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.workflow.WorkflowNodeExecution;
import com.qualityos.core.workflow.WorkflowNodeStatus;
import com.qualityos.core.workflow.WorkflowNodeType;
import com.qualityos.core.workflow.WorkflowNotFoundException;
import com.qualityos.core.workflow.WorkflowRun;
import com.qualityos.core.workflow.WorkflowRunDetail;
import com.qualityos.core.workflow.WorkflowStartRequest;
import com.qualityos.core.workflow.WorkflowStatus;
import com.qualityos.core.workflow.WorkflowValidationException;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** T018：{@code qos-agent workflow run} 的注册、JSON 标准输出与退出码。不启动 Spring。 */
class WorkflowCommandTest {

  private static final Instant STARTED = Instant.parse("2026-12-30T00:00:00Z");
  private static final Instant FINISHED = Instant.parse("2026-12-30T00:00:01Z");
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  @DisplayName("主命令注册 workflow，其下有 run")
  void cliRegistersWorkflowRun() {
    CommandLine cli = new CommandLine(new QualityOsCli());
    assertThat(cli.getSubcommands()).containsKey("workflow");
    assertThat(cli.getSubcommands().get("workflow").getSubcommands()).containsKey("run");
  }

  @Test
  @DisplayName("workflow run CI-Failure-Triage --output json 把运行写到 stdout 并以 0 退出")
  void runPrintsJsonAndExitsZero() throws Exception {
    AtomicReference<WorkflowStartRequest> seen = new AtomicReference<>();
    Execution execution =
        execute(
            request -> {
              seen.set(request);
              return detail("wfr-ci", WorkflowStatus.SUCCEEDED);
            },
            "CI-Failure-Triage",
            "--vars",
            "{\"buildId\":\"B-1001\"}",
            "--project",
            "order",
            "--env",
            "fat",
            "--output",
            "json");

    assertThat(execution.exitCode()).isEqualTo(WorkflowExitCode.SUCCEEDED);
    JsonNode json = MAPPER.readTree(execution.stdout());
    assertThat(json.path("workflowRunId").asText()).isEqualTo("wfr-ci");
    assertThat(json.path("status").asText()).isEqualTo("SUCCEEDED");
    assertThat(json.path("nodeExecutions")).hasSize(1);
    assertThat(json.path("nodeExecutions").get(0).path("nodeId").asText()).isEqualTo("triage");
    assertThat(seen.get().workflowName()).isEqualTo("CI-Failure-Triage");
    assertThat(seen.get().projectId()).isEqualTo("order");
    assertThat(seen.get().env()).isEqualTo("fat");
    assertThat(seen.get().async()).isFalse();
    assertThat(seen.get().varsJson()).contains("B-1001");
  }

  @Test
  @DisplayName("workflow run 在 --project/--env 作用域内调用引擎，结束后恢复原上下文")
  void runOpensProjectScopeForEngine() {
    AtomicReference<ProjectContext> observed = new AtomicReference<>();
    ProjectContext before = ProjectContextHolder.current();

    Execution execution =
        execute(
            request -> {
              observed.set(ProjectContextHolder.current());
              return detail("wfr-scope", WorkflowStatus.SUCCEEDED);
            },
            "CI-Failure-Triage",
            "--project",
            "order",
            "--env",
            "fat",
            "--output",
            "json");

    assertThat(execution.exitCode()).isEqualTo(WorkflowExitCode.SUCCEEDED);
    assertThat(observed.get().projectId()).isEqualTo("order");
    assertThat(observed.get().env()).isEqualTo("fat");
    assertThat(ProjectContextHolder.current()).isEqualTo(before);
  }

  @Test
  @DisplayName("非法 vars 以 2 退出且不调用引擎")
  void badVarsExitTwo() {
    AtomicReference<WorkflowStartRequest> seen = new AtomicReference<>();
    Execution execution =
        execute(
            request -> {
              seen.set(request);
              return detail("wfr-unused", WorkflowStatus.SUCCEEDED);
            },
            "CI-Failure-Triage",
            "--vars",
            "{",
            "--project",
            "order",
            "--env",
            "fat",
            "--output",
            "json");

    assertThat(execution.exitCode()).isEqualTo(WorkflowExitCode.INPUT_ERROR);
    assertThat(execution.stdout()).isBlank();
    assertThat(seen.get()).isNull();
  }

  @Test
  @DisplayName("未知工作流与图校验失败都以 2 退出")
  void unknownAndInvalidExitTwo() {
    Execution missing =
        execute(
            request -> {
              throw new WorkflowNotFoundException("未知工作流");
            },
            "CI-Failure-Triage",
            "--output",
            "json");
    Execution invalid =
        execute(
            request -> {
              throw new WorkflowValidationException("普通边存在隐式环");
            },
            "CI-Failure-Triage",
            "--output",
            "json");

    assertThat(missing.exitCode()).isEqualTo(WorkflowExitCode.INPUT_ERROR);
    assertThat(invalid.exitCode()).isEqualTo(WorkflowExitCode.INPUT_ERROR);
    assertThat(missing.stdout()).isBlank();
  }

  @Test
  @DisplayName("失败、预算、超时和取消使用约定退出码")
  void terminalStatusesUsePinnedExitCodes() {
    assertThat(exitFor(WorkflowStatus.FAILED)).isEqualTo(WorkflowExitCode.FAILED);
    assertThat(exitFor(WorkflowStatus.BUDGET_EXCEEDED)).isEqualTo(WorkflowExitCode.FAILED);
    assertThat(exitFor(WorkflowStatus.TIMED_OUT)).isEqualTo(WorkflowExitCode.TIMED_OUT);
    assertThat(exitFor(WorkflowStatus.CANCELLED)).isEqualTo(WorkflowExitCode.CANCELLED);
  }

  private static int exitFor(WorkflowStatus status) {
    return execute(request -> detail("wfr-status", status), "CI-Failure-Triage", "--output", "json")
        .exitCode();
  }

  private static Execution execute(WorkflowCommand.WorkflowRunner runner, String... args) {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    CommandLine line = new CommandLine(new WorkflowCommand.Run(runner));
    line.setOut(new PrintWriter(stdout, true, StandardCharsets.UTF_8));
    line.setErr(new PrintWriter(stderr, true, StandardCharsets.UTF_8));
    int exitCode = line.execute(args);
    return new Execution(
        exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
  }

  private static WorkflowRunDetail detail(String runId, WorkflowStatus status) {
    WorkflowRun run =
        new WorkflowRun(
            runId,
            "CI-Failure-Triage",
            1,
            "order",
            "fat",
            "trc-cli",
            status,
            null,
            "{}",
            "{\"category\":\"ENV_FLAKY\"}",
            null,
            null,
            null,
            0,
            0,
            0,
            0,
            STARTED,
            FINISHED);
    WorkflowNodeExecution node =
        new WorkflowNodeExecution(
            "wfx-1",
            runId,
            "triage",
            WorkflowNodeType.AGENT_NODE,
            1,
            WorkflowNodeStatus.SUCCEEDED,
            null,
            "{}",
            "{}",
            null,
            0,
            0,
            0,
            1L,
            STARTED,
            FINISHED);
    return new WorkflowRunDetail(run, List.of(node));
  }

  private record Execution(int exitCode, String stdout, String stderr) {}
}

package com.qualityos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.cli.QualityOsCli;
import com.qualityos.core.eval.EvalExitCode;
import com.qualityos.core.eval.EvalGateStatus;
import com.qualityos.core.eval.EvalNotFoundException;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalRunDetail;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** {@code eval run} 保持 059 的退出码，门禁失败是 4。不启动 Spring。 */
class EvalRunCommandTest {

  private static final Instant STARTED = Instant.parse("2026-12-30T00:00:00Z");

  @Test
  @DisplayName("主命令仍注册 eval，其下有 run")
  void cliRegistersEvalRun() {
    CommandLine cli = new CommandLine(new QualityOsCli());
    assertThat(cli.getSubcommands()).containsKey("eval");
    assertThat(cli.getSubcommands().get("eval").getSubcommands()).containsKey("run");
  }

  @Test
  @DisplayName("门禁失败退出 4，JSON 不含时刻")
  void gateFailedExitsFour() throws Exception {
    Execution execution =
        execute(
            request -> detail(EvalGateStatus.GATE_FAILED),
            "--dataset",
            "eds",
            "--target-agent",
            "qa");
    assertThat(execution.exitCode()).isEqualTo(EvalExitCode.GATE_FAILED.code());
    assertThat(execution.stdout()).contains("GATE_FAILED").doesNotContain("startedAt");
  }

  @Test
  @DisplayName("未知评测集退出 3")
  void missingDatasetIsInputError() {
    Execution execution =
        execute(
            request -> {
              throw new EvalNotFoundException("评测集不存在");
            },
            "--dataset",
            "missing",
            "--target-workflow",
            "PR-CaseGen");
    assertThat(execution.exitCode()).isEqualTo(EvalExitCode.INPUT_ERROR.code());
  }

  @Test
  @DisplayName("两个目标同时给出时退出 3")
  void bothTargetsRejected() {
    Execution execution =
        execute(
            request -> detail(EvalGateStatus.GATE_PASSED),
            "--dataset",
            "eds",
            "--target-agent",
            "qa",
            "--target-workflow",
            "Auto-Heal");
    assertThat(execution.exitCode()).isEqualTo(EvalExitCode.INPUT_ERROR.code());
  }

  private static Execution execute(EvalCommand.EvalRunRunner runner, String... args) {
    ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    CommandLine line = new CommandLine(new EvalCommand.Run(runner));
    line.setOut(new PrintWriter(stdout, true, StandardCharsets.UTF_8));
    line.setErr(new PrintWriter(stderr, true, StandardCharsets.UTF_8));
    int exitCode = line.execute(args);
    return new Execution(
        exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
  }

  private static EvalRunDetail detail(EvalGateStatus status) {
    EvalRun run =
        new EvalRun(
            "evr-1", "eds", "order", "fat", "AGENT", "qa", null, status, List.of(), 1, 1, 1.0, 1.0,
            1.0, 0, STARTED, STARTED);
    return new EvalRunDetail(run, List.of());
  }

  private record Execution(int exitCode, String stdout, String stderr) {}
}

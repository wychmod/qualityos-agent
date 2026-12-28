package com.qualityos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.run.SingleRunExitCode;
import com.qualityos.core.run.SingleRunOutput;
import com.qualityos.core.run.SingleRunRequest;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/**
 * TC-Q02-06：CLI --project 与 --env 合法透传（支持 json / json2 / --resume）； 非法字符与 enforce-explicit 缺参在阶段
 * A（零 Spring 启动）精确以退出码 2 拒绝。
 */
class RunCommandProjectScopeTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  @DisplayName("TC-Q02-06：合法 --project order --env fat 透传并在 json 与 json2 中输出正确作用域")
  void validProjectAndEnvPropagatedToRequestAndJsonAndJson2Output() throws Exception {
    for (String format : new String[] {"json", "json2"}) {
      AtomicReference<SingleRunRequest> captured = new AtomicReference<>();
      RunCommand command =
          new RunCommand(
              Duration.ofSeconds(60),
              Duration.ofHours(1),
              Duration.ofSeconds(1),
              (request, cancel, events) -> {
                captured.set(request);
                return new SingleRunOutput(
                        "COMPLETED",
                        0,
                        request.agentName(),
                        "run_1",
                        "sess_1",
                        "trace_1",
                        "ok",
                        null,
                        null,
                        12L,
                        false,
                        Instant.parse("2026-12-28T00:00:00Z"))
                    .withProjectScope(request.projectId(), request.env());
              },
              code -> {});

      ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
      PrintStream originalOut = System.out;
      int exitCode;
      try {
        System.setOut(new PrintStream(outBytes, true, StandardCharsets.UTF_8));
        exitCode =
            new CommandLine(command)
                .execute(
                    "--agent",
                    "qa-bot",
                    "--message",
                    "hello",
                    "--project",
                    "order",
                    "--env",
                    "fat",
                    "--output",
                    format);
      } finally {
        System.setOut(originalOut);
      }

      assertThat(exitCode).isZero();
      assertThat(captured.get()).isNotNull();
      assertThat(captured.get().projectId()).isEqualTo("order");
      assertThat(captured.get().env()).isEqualTo("fat");

      JsonNode json = MAPPER.readTree(outBytes.toString(StandardCharsets.UTF_8));
      assertThat(json.get("status").asText()).isEqualTo("COMPLETED");
      assertThat(json.get("projectId").asText()).isEqualTo("order");
      assertThat(json.get("env").asText()).isEqualTo("fat");
    }
  }

  @Test
  @DisplayName("TC-Q02-06：--resume 模式同样透传 --project 与 --env 到 SingleRunRequest")
  void resumeForwardsProjectAndEnv() {
    AtomicReference<SingleRunRequest> captured = new AtomicReference<>();
    RunCommand command =
        new RunCommand(
            Duration.ofSeconds(60),
            Duration.ofHours(1),
            Duration.ofSeconds(1),
            (request, cancel, events) -> {
              captured.set(request);
              return new SingleRunOutput(
                      "COMPLETED",
                      0,
                      "qa-bot",
                      "run_2",
                      "sess_1",
                      "trace_2",
                      "resumed",
                      null,
                      null,
                      8L,
                      false,
                      Instant.parse("2026-12-28T00:00:00Z"))
                  .withProjectScope(request.projectId(), request.env());
            },
            code -> {});

    ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    PrintStream originalOut = System.out;
    int exitCode;
    try {
      System.setOut(new PrintStream(outBytes, true, StandardCharsets.UTF_8));
      exitCode =
          new CommandLine(command)
              .execute(
                  "--resume", "run_1", "--project", "order", "--env", "fat", "--output", "json");
    } finally {
      System.setOut(originalOut);
    }

    assertThat(exitCode).isZero();
    assertThat(captured.get().resume()).isTrue();
    assertThat(captured.get().projectId()).isEqualTo("order");
    assertThat(captured.get().env()).isEqualTo("fat");
  }

  @Test
  @DisplayName("TC-Q02-06：非法 --project/--env 与 enforce-explicit=true 缺参均在阶段 A 以精确退出码 2 拒绝且零执行器调用")
  void invalidProjectOrEnvOrMissingUnderEnforceExplicitRejectedWithExitCode2() {
    AtomicInteger executorCalls = new AtomicInteger();
    RunCommand command =
        new RunCommand(
            Duration.ofSeconds(60),
            Duration.ofHours(1),
            Duration.ofSeconds(1),
            (request, cancel, events) -> {
              executorCalls.incrementAndGet();
              throw new AssertionError("非法参数不应进入执行器");
            },
            code -> {});

    assertStageAExitCode2(
        command,
        "--agent",
        "qa-bot",
        "--message",
        "hello",
        "--project",
        "../etc",
        "--env",
        "fat",
        "--output",
        "json");
    assertStageAExitCode2(
        command,
        "--agent",
        "qa-bot",
        "--message",
        "hello",
        "--project",
        "order",
        "--env",
        "PROD!",
        "--output",
        "json");

    String previous = System.getProperty("qualityos.project.enforce-explicit");
    try {
      System.setProperty("qualityos.project.enforce-explicit", "true");
      assertStageAExitCode2(
          command,
          "--agent",
          "qa-bot",
          "--message",
          "hello",
          "--project",
          "order",
          "--output",
          "json");
    } finally {
      if (previous == null) {
        System.clearProperty("qualityos.project.enforce-explicit");
      } else {
        System.setProperty("qualityos.project.enforce-explicit", previous);
      }
    }

    assertThat(executorCalls.get()).isZero();
  }

  private static void assertStageAExitCode2(RunCommand command, String... args) {
    ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    PrintStream originalOut = System.out;
    int exitCode;
    try {
      System.setOut(new PrintStream(outBytes, true, StandardCharsets.UTF_8));
      exitCode = new CommandLine(command).execute(args);
    } finally {
      System.setOut(originalOut);
    }
    assertThat(exitCode).isEqualTo(SingleRunExitCode.INPUT_ERROR.code());
  }
}

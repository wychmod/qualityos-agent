package com.qualityos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PRD-Q04 / TC-Q04-06：{@code qos-agent run --image <path>}。
 *
 * <p>本用例只测<b>阶段 A</b>（零 Spring）与「合法输入真的进入执行器」：阶段 A 的任何拒绝都必须在启动 Spring 之前以退出码 {@code 2}
 * 结束，执行器一次都不能被调用。端到端的 ReAct / Provider 链路已由 {@code MultimodalVisionRuntimeTest}（TC-Q04-01/02/05） 与
 * {@code McpScreenshotLoopTest}（TC-Q04-03）覆盖，这里不重复搭整机。
 */
class RunCommandImageTest {

  private static final Duration DEFAULT = Duration.ofSeconds(60);
  private static final Duration MAX = Duration.ofSeconds(3600);

  private static final byte[] PNG =
      concat(
          new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A},
          "cli-shot".getBytes(StandardCharsets.US_ASCII));

  @TempDir Path tempDir;

  @Test
  @DisplayName("TC-Q04-06：合法 PNG + --output json 进入执行器并退出 0")
  void validPngRunsThroughExecutor() throws IOException {
    Path image = writePng("shot.png");
    AtomicInteger executions = new AtomicInteger();
    RunCommand command =
        command(
            (request, token, events) -> {
              executions.incrementAndGet();
              return new com.qualityos.core.run.SingleRunOutput(
                  "COMPLETED",
                  0,
                  request.agentName(),
                  "run-1",
                  "s-1",
                  null,
                  "done",
                  null,
                  null,
                  0L,
                  false,
                  java.time.Instant.EPOCH,
                  "COMPLETED",
                  null,
                  null,
                  com.qualityos.core.run.SingleRunOutcomeResolver.fromStatusName(
                      "COMPLETED", "COMPLETED", false),
                  request.projectId(),
                  request.env(),
                  null);
            });
    command.agent = "qa-ui";
    command.message = "检查登录弹窗对齐";
    command.output = "json";
    command.images = List.of(image.toString());

    int exitCode = command.call();

    assertThat(exitCode).isZero();
    assertThat(executions.get()).as("合法图片必须真的进入执行器").isEqualTo(1);
    assertThat(RunCommand.validateImagePaths(List.of(image.toString()))).hasSize(1);
  }

  @Test
  @DisplayName("TC-Q04-06：--image 与 --resume 互斥 → 退出码 2，执行器零调用")
  void imageIsMutuallyExclusiveWithResume() throws IOException {
    Path image = writePng("shot.png");
    AtomicInteger executions = new AtomicInteger();
    RunCommand command =
        command(
            (request, token, events) -> {
              executions.incrementAndGet();
              return new com.qualityos.core.run.SingleRunOutput(
                  "COMPLETED",
                  0,
                  request.agentName(),
                  "run-1",
                  "s-1",
                  null,
                  "done",
                  null,
                  null,
                  0L,
                  false,
                  java.time.Instant.EPOCH,
                  "COMPLETED",
                  null,
                  null,
                  com.qualityos.core.run.SingleRunOutcomeResolver.fromStatusName(
                      "COMPLETED", "COMPLETED", false),
                  request.projectId(),
                  request.env(),
                  null);
            });
    command.agent = "qa-ui";
    command.output = "json";
    command.resumeRunId = "run-existing";
    command.images = List.of(image.toString());

    int exitCode = command.call();

    assertThat(exitCode).isEqualTo(2);
    assertThat(executions.get()).isZero();
  }

  @Test
  @DisplayName("TC-Q04-06：伪造 PNG（脚本头）→ 阶段 A 退出码 2，执行器零调用")
  void spoofedPngIsRejectedInStageA() throws IOException {
    Path fake = tempDir.resolve("fake.png");
    Files.write(fake, "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8));
    AtomicInteger executions = new AtomicInteger();
    RunCommand command =
        command(
            (request, token, events) -> {
              executions.incrementAndGet();
              return new com.qualityos.core.run.SingleRunOutput(
                  "COMPLETED",
                  0,
                  request.agentName(),
                  "run-1",
                  "s-1",
                  null,
                  "done",
                  null,
                  null,
                  0L,
                  false,
                  java.time.Instant.EPOCH,
                  "COMPLETED",
                  null,
                  null,
                  com.qualityos.core.run.SingleRunOutcomeResolver.fromStatusName(
                      "COMPLETED", "COMPLETED", false),
                  request.projectId(),
                  request.env(),
                  null);
            });
    command.agent = "qa-ui";
    command.message = "看这张图";
    command.output = "json";
    command.images = List.of(fake.toString());

    int exitCode = command.call();

    assertThat(exitCode).isEqualTo(2);
    assertThat(executions.get()).isZero();
  }

  @Test
  @DisplayName("TC-Q04-06：不存在 / 目录 / 超体积的 --image → 退出码 2")
  void invalidImagePathsExitTwo() throws IOException {
    assertThat(validateExitCode(List.of(tempDir.resolve("missing.png").toString()), "看这张图", false))
        .isEqualTo(2);
    assertThat(validateExitCode(List.of(tempDir.toString()), "看这张图", false)).isEqualTo(2);

    Path oversized = tempDir.resolve("huge.png");
    byte[] huge = new byte[6 * 1024 * 1024];
    System.arraycopy(PNG, 0, huge, 0, PNG.length);
    Files.write(oversized, huge);
    assertThat(validateExitCode(List.of(oversized.toString()), "看这张图", false)).isEqualTo(2);
  }

  @Test
  @DisplayName("TC-Q04-06：超过 8 张 --image → 退出码 2")
  void tooManyImagesExitTwo() throws IOException {
    Path image = writePng("shot.png");
    List<String> nine =
        java.util.stream.IntStream.rangeClosed(1, 9).mapToObj(i -> image.toString()).toList();
    assertThat(validateExitCode(nine, "看这些图", false)).isEqualTo(2);
  }

  @Test
  @DisplayName("TC-Q04-06：纯图消息（无 --message）合法，进入执行器")
  void imageOnlyMessageIsAccepted() throws IOException {
    Path image = writePng("shot.png");
    AtomicInteger executions = new AtomicInteger();
    RunCommand command =
        command(
            (request, token, events) -> {
              executions.incrementAndGet();
              return new com.qualityos.core.run.SingleRunOutput(
                  "COMPLETED",
                  0,
                  request.agentName(),
                  "run-1",
                  "s-1",
                  null,
                  "done",
                  null,
                  null,
                  0L,
                  false,
                  java.time.Instant.EPOCH,
                  "COMPLETED",
                  null,
                  null,
                  com.qualityos.core.run.SingleRunOutcomeResolver.fromStatusName(
                      "COMPLETED", "COMPLETED", false),
                  request.projectId(),
                  request.env(),
                  null);
            });
    command.agent = "qa-ui";
    command.output = "json";
    command.images = List.of(image.toString());

    int exitCode = command.call();

    assertThat(exitCode).isZero();
    assertThat(executions.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("回归（019/020）：无 --image 的纯文本请求逐字节不变——阶段 A 不产生图片、执行器照常调用")
  void plainTextRegressionWithoutImages() {
    AtomicInteger executions = new AtomicInteger();
    RunCommand command =
        command(
            (request, token, events) -> {
              executions.incrementAndGet();
              return new com.qualityos.core.run.SingleRunOutput(
                  "COMPLETED",
                  0,
                  request.agentName(),
                  "run-1",
                  "s-1",
                  null,
                  "done",
                  null,
                  null,
                  0L,
                  false,
                  java.time.Instant.EPOCH,
                  "COMPLETED",
                  null,
                  null,
                  com.qualityos.core.run.SingleRunOutcomeResolver.fromStatusName(
                      "COMPLETED", "COMPLETED", false),
                  request.projectId(),
                  request.env(),
                  null);
            });
    command.agent = "qa-ui";
    command.message = "纯文本任务";
    command.output = "json";

    int exitCode = command.call();

    assertThat(exitCode).isZero();
    assertThat(executions.get()).isEqualTo(1);
    assertThat(RunCommand.validateImagePaths(List.of())).isEmpty();
    assertThat(RunCommand.validateImagePaths(null)).isEmpty();
  }

  /** 走到 {@link RunCommand#validateStageA} 并返回其退出码（执行器一旦被调用立即失败）。 */
  private int validateExitCode(List<String> images, String message, boolean stdin) {
    RunCommand command =
        new RunCommand(
            DEFAULT,
            MAX,
            Duration.ofSeconds(1),
            (request, token, events) -> {
              throw new AssertionError("阶段 A 拒绝后不得进入执行");
            },
            code -> {});
    command.agent = "qa-ui";
    command.message = message;
    command.output = "json";
    command.images = images;
    if (stdin) {
      command.stdin = true;
      command.message = null;
      return command.call();
    }
    return command.call();
  }

  private static RunCommand command(RunCommand.SingleRunExecutor executor) {
    return new RunCommand(DEFAULT, MAX, Duration.ofSeconds(1), executor, code -> {});
  }

  private Path writePng(String name) throws IOException {
    Path image = tempDir.resolve(name);
    Files.write(image, PNG);
    return image;
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] joined = new byte[first.length + second.length];
    System.arraycopy(first, 0, joined, 0, first.length);
    System.arraycopy(second, 0, joined, first.length, second.length);
    return joined;
  }
}

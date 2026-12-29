package com.qualityos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.filechange.TaskWorkspace;
import com.qualityos.core.filechange.TaskWorkspaceContext;
import com.qualityos.core.filechange.TaskWorkspaceStatus;
import com.qualityos.core.filechange.TaskWorkspaceType;
import com.qualityos.tool.ToolFailureException;
import com.qualityos.tool.sandbox.PermissiveSandbox;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

/**
 * TC-Q06-03：本机有 Docker 且镜像存在时才跑。守护进程或镜像缺失时整类跳过，默认 {@code mvn verify} 保持绿色。
 *
 * <p>命令在容器内执行（{@code /bin/sh}、{@code /bin/sleep}），不调用宿主机可执行文件。
 */
class DockerSandboxBackendIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final List<String> IMAGE_CANDIDATES =
      List.of("alpine:3.20", "alpine:3", "alpine", "busybox:latest", "busybox");
  private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(20);

  private static volatile String image;
  private static volatile boolean probed;

  @TempDir Path tempDir;

  /** 条件在 {@code @BeforeAll} 之前求值，探活必须放在这里。 */
  static boolean dockerReady() {
    if (!probed) {
      probed = true;
      if (dockerOk(List.of("docker", "version"))) {
        for (String candidate : IMAGE_CANDIDATES) {
          if (dockerOk(List.of("docker", "image", "inspect", candidate))) {
            image = candidate;
            break;
          }
        }
      }
    }
    return image != null;
  }

  @Test
  @EnabledIf("dockerReady")
  @org.junit.jupiter.api.DisplayName("TC-Q06-03 大输出截断，超时后容器名为 qos-run- 的残留为 0")
  void largeStdoutTruncatedAndTimeoutLeavesNoContainer() throws Exception {
    List<String> before = containerIds();
    Path workspace = Files.createDirectory(tempDir.resolve("ws"));
    DockerSandboxBackend backend = backend();
    try (TaskWorkspaceContext.Scope ignored = TaskWorkspaceContext.open(workspaceOf(workspace))) {
      String json =
          new ShellTools(
                  new PermissiveSandbox(), Duration.ofSeconds(30), 128, 128, 0, null, backend)
              .shell(
                  "/bin/sh",
                  List.of(
                      "-c",
                      "i=0; while [ \"$i\" -lt 80 ]; do echo 0123456789abcdef; i=$((i+1)); done"));
      JsonNode success = MAPPER.readTree(json);
      assertThat(success.path("terminationStatus").asText()).isEqualTo("EXITED");
      assertThat(success.path("exitCode").asInt()).isZero();
      assertThat(success.path("stdoutTruncated").asBoolean()).isTrue();
      assertThat(success.path("stdout").asText().length()).isLessThanOrEqualTo(128);

      assertThatThrownBy(
              () ->
                  new ShellTools(
                          new PermissiveSandbox(),
                          Duration.ofSeconds(2),
                          256,
                          256,
                          0,
                          null,
                          backend)
                      .shell("/bin/sleep", List.of("60")))
          .isInstanceOf(ToolFailureException.class)
          .satisfies(
              error -> {
                String message = error.getMessage();
                int split = message.indexOf('\n');
                assertThat(split).isPositive();
                JsonNode failed = read(message.substring(split + 1));
                assertThat(failed.path("terminationStatus").asText()).isEqualTo("TIMED_OUT");
              });
    }
    assertThat(newContainers(before)).isEmpty();
  }

  private DockerSandboxBackend backend() {
    ContainerSandboxProperties properties = new ContainerSandboxProperties();
    properties.getDocker().setDefaultImage(image);
    properties.getDocker().getImageAllowlist().add(image);
    return new DockerSandboxBackend(properties, ShellTools.defaultLauncher());
  }

  private static TaskWorkspace workspaceOf(Path root) {
    Instant now = Instant.parse("2026-01-01T00:00:00Z");
    return new TaskWorkspace(
        "wsdocker1",
        null,
        null,
        null,
        "u1",
        TaskWorkspaceType.DIRECTORY,
        root,
        null,
        null,
        null,
        TaskWorkspaceStatus.ACTIVE,
        null,
        null,
        now,
        now,
        null);
  }

  private static JsonNode read(String json) {
    try {
      return MAPPER.readTree(json);
    } catch (IOException e) {
      throw new IllegalStateException(json, e);
    }
  }

  private static List<String> newContainers(List<String> before) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    List<String> extra = List.of();
    while (System.nanoTime() < deadline) {
      extra = new ArrayList<>(containerIds());
      extra.removeAll(before);
      if (extra.isEmpty()) {
        return List.of();
      }
      Thread.sleep(250L);
    }
    return extra;
  }

  private static List<String> containerIds() {
    String output = dockerOutput(List.of("docker", "ps", "-aq", "--filter", "name=qos-run-"));
    if (output.isBlank()) {
      return List.of();
    }
    return List.of(output.split("\\R"));
  }

  private static boolean dockerOk(List<String> command) {
    try {
      Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
      drain(process);
      return process.waitFor(PROBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
          && process.exitValue() == 0;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static String dockerOutput(List<String> command) {
    try {
      Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
      String output = drain(process);
      process.waitFor(PROBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
      return output;
    } catch (IOException e) {
      return "";
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "";
    }
  }

  private static String drain(Process process) throws IOException {
    return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
  }
}

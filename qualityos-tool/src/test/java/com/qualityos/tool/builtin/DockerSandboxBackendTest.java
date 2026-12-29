package com.qualityos.tool.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-Q06-01 / TC-Q06-02：容器 argv 硬化与守护进程失败关闭。 */
class DockerSandboxBackendTest {

  @TempDir Path tempDir;

  @Test
  @DisplayName("TC-Q06-01 硬化 argv、镜像白名单与工作区拒绝")
  void hardenedArgvAndDenials() throws Exception {
    RecordingLauncher launcher = new RecordingLauncher();
    DockerSandboxBackend backend = backend(launcher, "alpine:3", List.of("alpine"));
    Path workspace = Files.createDirectories(tempDir.resolve("task"));

    CommandExecutionBackend.LaunchedCommand launched =
        backend.launch(List.of("echo", "hi"), workspace);
    List<String> run =
        launcher.commands.stream()
            .filter(command -> "run".equals(command.get(1)))
            .findFirst()
            .orElseThrow();
    assertThat(run)
        .contains("--rm", "--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges");
    assertThat(run)
        .contains("--cpus=1.0", "--memory=512m", "--pids-limit=128", "--user=65534:65534");
    assertThat(run).contains("--network=none", "-w", "/workspace", "alpine:3", "echo", "hi");
    assertThat(run.get(run.indexOf("--name") + 1)).startsWith("qos-run-");
    assertThat(run).anyMatch(token -> token.contains(":/workspace:rw"));
    assertThat(run).anyMatch(token -> token.startsWith("/tmp:rw,noexec,nosuid,size="));

    launched.cleanup().close();
    assertThat(launcher.commands).anyMatch(command -> command.contains("kill"));
    assertThat(launcher.commands)
        .anyMatch(command -> command.contains("rm") && command.contains("-f"));

    RecordingLauncher denied = new RecordingLauncher();
    DockerSandboxBackend closed = backend(denied, "-evil", List.of("alpine"));
    assertThatThrownBy(() -> closed.launch(List.of("echo"), workspace))
        .isInstanceOf(ContainerSandboxException.class)
        .extracting(error -> ((ContainerSandboxException) error).errorCode())
        .isEqualTo(ContainerSandboxException.IMAGE_NOT_ALLOWED);
    assertThat(denied.commands).isEmpty();

    DockerSandboxBackend unlisted = backend(denied, "ubuntu:24.04", List.of("alpine"));
    assertThatThrownBy(() -> unlisted.launch(List.of("echo"), workspace))
        .isInstanceOf(ContainerSandboxException.class)
        .extracting(error -> ((ContainerSandboxException) error).errorCode())
        .isEqualTo(ContainerSandboxException.IMAGE_NOT_ALLOWED);

    DockerSandboxBackend noWorkspace = backend(denied, "alpine:3", List.of("alpine"));
    assertThatThrownBy(() -> noWorkspace.launch(List.of("echo"), null))
        .isInstanceOf(ContainerSandboxException.class)
        .extracting(error -> ((ContainerSandboxException) error).errorCode())
        .isEqualTo(ContainerSandboxException.WORKDIR_OUTSIDE_TASK_WORKSPACE);
    assertThatThrownBy(() -> noWorkspace.launch(List.of("echo"), Path.of("/etc")))
        .isInstanceOf(ContainerSandboxException.class)
        .extracting(error -> ((ContainerSandboxException) error).errorCode())
        .isEqualTo(ContainerSandboxException.WORKDIR_OUTSIDE_TASK_WORKSPACE);
    assertThat(denied.commands).isEmpty();
  }

  @Test
  @DisplayName("TC-Q06-01 环境网络命中后写入 --network，非法网络失败关闭")
  void envNetworkIsValidated() throws Exception {
    RecordingLauncher launcher = new RecordingLauncher();
    ContainerSandboxProperties properties = properties("alpine:3", List.of("alpine"));
    properties.getDocker().getEnvNetworks().put("order:fat", "qos-net-order-fat");
    DockerSandboxBackend backend = new DockerSandboxBackend(properties, launcher);
    Path workspace = Files.createDirectories(tempDir.resolve("net"));
    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext("order", "fat"))) {
      backend.launch(List.of("echo"), workspace);
    }
    List<String> run =
        launcher.commands.stream()
            .filter(command -> "run".equals(command.get(1)))
            .findFirst()
            .orElseThrow();
    assertThat(run).contains("--network=qos-net-order-fat");

    properties.getDocker().setDefaultNetwork("bad network");
    properties.getDocker().getEnvNetworks().clear();
    RecordingLauncher invalid = new RecordingLauncher();
    DockerSandboxBackend rejected = new DockerSandboxBackend(properties, invalid);
    assertThatThrownBy(() -> rejected.launch(List.of("echo"), workspace))
        .isInstanceOf(ContainerSandboxException.class)
        .extracting(error -> ((ContainerSandboxException) error).errorCode())
        .isEqualTo(ContainerSandboxException.SANDBOX_BACKEND_UNAVAILABLE);
    assertThat(invalid.commands).isEmpty();
  }

  @Test
  @DisplayName("TC-Q06-02 守护进程不可用时拒绝，且不回落本机后端")
  void unavailableDaemonDoesNotFallBack() throws Exception {
    RecordingLauncher launcher = new RecordingLauncher();
    launcher.failVersion = true;
    AtomicInteger localLaunches = new AtomicInteger();
    LocalProcessBackend local =
        new LocalProcessBackend(
            (command, directory) -> {
              localLaunches.incrementAndGet();
              return new ExitProcess();
            });
    DockerSandboxBackend backend = backend(launcher, "alpine:3", List.of("alpine"));
    Path workspace = Files.createDirectories(tempDir.resolve("down"));
    assertThatThrownBy(() -> backend.launch(List.of("echo"), workspace))
        .isInstanceOf(ContainerSandboxException.class)
        .extracting(error -> ((ContainerSandboxException) error).errorCode())
        .isEqualTo(ContainerSandboxException.SANDBOX_BACKEND_UNAVAILABLE);
    assertThat(launcher.commands).isEmpty();
    assertThat(local.backendName()).isEqualTo("local");
    assertThat(localLaunches).hasValue(0);
    assertThat(backend.backendName()).isEqualTo("docker");
  }

  private static DockerSandboxBackend backend(
      RecordingLauncher launcher, String image, List<String> allowlist) {
    return new DockerSandboxBackend(properties(image, allowlist), launcher);
  }

  private static ContainerSandboxProperties properties(String image, List<String> allowlist) {
    ContainerSandboxProperties properties = new ContainerSandboxProperties();
    properties.setBackend("docker");
    properties.getDocker().setDefaultImage(image);
    properties.getDocker().setImageAllowlist(new ArrayList<>(allowlist));
    return properties;
  }

  private static final class RecordingLauncher implements ShellProcessLauncher {

    private final List<List<String>> commands = new CopyOnWriteArrayList<>();
    private boolean failVersion;

    @Override
    public Process start(List<String> command, Path directory) throws IOException {
      if (failVersion && command.size() > 1 && "version".equals(command.get(1))) {
        throw new IOException("daemon down");
      }
      commands.add(List.copyOf(command));
      return new ExitProcess();
    }
  }

  /** 立刻以 0 退出的进程，只够探活和 argv 断言。 */
  private static final class ExitProcess extends Process {

    @Override
    public OutputStream getOutputStream() {
      return OutputStream.nullOutputStream();
    }

    @Override
    public InputStream getInputStream() {
      return new ByteArrayInputStream(new byte[0]);
    }

    @Override
    public InputStream getErrorStream() {
      return new ByteArrayInputStream(new byte[0]);
    }

    @Override
    public int waitFor() {
      return 0;
    }

    @Override
    public int exitValue() {
      return 0;
    }

    @Override
    public void destroy() {
      // 探活失败路径会调用，测试进程没有真实子进程。
    }
  }
}

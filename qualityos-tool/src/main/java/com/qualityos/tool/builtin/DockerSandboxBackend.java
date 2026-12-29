package com.qualityos.tool.builtin;

import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 把 shell argv 放进一次性硬化容器。进程构造只走注入的 {@link ShellProcessLauncher}，本类不碰 {@code ProcessBuilder}。
 *
 * <p>拒绝顺序固定：工作区 → 镜像白名单 → 网络名 → 守护进程探活 → {@code docker run}。镜像被拒时启动器调用次数为 0。
 */
public final class DockerSandboxBackend implements CommandExecutionBackend {

  private static final Pattern IMAGE = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._:/@-]{0,255}$");

  private static final Pattern NETWORK = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$");

  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private static final long HEALTH_TIMEOUT_SECONDS = 5L;

  private static final int DRIVE_PREFIX_LENGTH = 2;

  private static final char DRIVE_SEPARATOR = ':';

  private static final String ROOT = "/";

  private final ContainerSandboxProperties properties;
  private final ShellProcessLauncher launcher;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ContainerSandboxProperties 是注入的配置单例，本类不返回它，也不暴露其内部集合。" + "撤销条件：新增返回该字段的 getter。")
  public DockerSandboxBackend(
      ContainerSandboxProperties properties, ShellProcessLauncher launcher) {
    this.properties = properties;
    this.launcher = launcher == null ? ShellTools.defaultLauncher() : launcher;
  }

  @Override
  public String backendName() {
    return "docker";
  }

  @Override
  public LaunchedCommand launch(List<String> command, Path directory) throws IOException {
    Path workspace = requireWorkspace(directory);
    String image = requireImage();
    String network = requireNetwork();
    assertDaemonHealthy();
    String name = containerName();
    List<String> argv = runArgv(name, workspace, image, network, command);
    Process process = launcher.start(argv, null);
    String binary = binary();
    return new LaunchedCommand(process, () -> cleanup(binary, name));
  }

  private Path requireWorkspace(Path directory) {
    if (directory == null || forbidden(directory)) {
      throw denied(ContainerSandboxException.WORKDIR_OUTSIDE_TASK_WORKSPACE, "任务工作区路径不可挂载");
    }
    Path real;
    try {
      real = directory.toRealPath();
    } catch (IOException e) {
      throw denied(ContainerSandboxException.WORKDIR_OUTSIDE_TASK_WORKSPACE, "任务工作区路径无法解析");
    }
    if (forbidden(real)) {
      throw denied(ContainerSandboxException.WORKDIR_OUTSIDE_TASK_WORKSPACE, "任务工作区路径不可挂载");
    }
    return real;
  }

  private String requireImage() {
    ContainerSandboxProperties.Docker docker = docker();
    String image = docker.getDefaultImage() == null ? "" : docker.getDefaultImage().trim();
    if (!IMAGE.matcher(image).matches()) {
      throw denied(ContainerSandboxException.IMAGE_NOT_ALLOWED, "镜像名未通过校验");
    }
    List<String> allowlist = docker.getImageAllowlist();
    if (allowlist == null || allowlist.isEmpty()) {
      throw denied(ContainerSandboxException.IMAGE_NOT_ALLOWED, "镜像白名单为空，已拒绝执行");
    }
    for (String prefix : allowlist) {
      if (prefix != null && !prefix.isEmpty() && image.startsWith(prefix)) {
        return image;
      }
    }
    throw denied(ContainerSandboxException.IMAGE_NOT_ALLOWED, "镜像不在白名单内");
  }

  private String requireNetwork() {
    ContainerSandboxProperties.Docker docker = docker();
    String network = docker.getDefaultNetwork();
    ProjectContext context = ProjectContextHolder.currentOrNull();
    if (context != null) {
      String key = context.projectId() + ":" + context.env();
      Map<String, String> networks = docker.getEnvNetworks();
      if (networks != null && networks.containsKey(key)) {
        network = networks.get(key);
      }
    }
    if (network == null || !NETWORK.matcher(network).matches()) {
      throw denied(ContainerSandboxException.SANDBOX_BACKEND_UNAVAILABLE, "容器网络名未通过校验");
    }
    return network;
  }

  private void assertDaemonHealthy() {
    List<String> probe = List.of(binary(), "version");
    Process process;
    try {
      process = launcher.start(probe, null);
    } catch (IOException e) {
      throw denied(ContainerSandboxException.SANDBOX_BACKEND_UNAVAILABLE, "docker 守护进程不可用");
    }
    try {
      boolean finished = process.waitFor(HEALTH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      if (!finished || process.exitValue() != 0) {
        process.destroyForcibly();
        throw denied(ContainerSandboxException.SANDBOX_BACKEND_UNAVAILABLE, "docker 守护进程探活失败");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      process.destroyForcibly();
      throw denied(ContainerSandboxException.SANDBOX_BACKEND_UNAVAILABLE, "docker 探活被中断");
    }
  }

  private List<String> runArgv(
      String name, Path workspace, String image, String network, List<String> command) {
    ContainerSandboxProperties.Docker docker = docker();
    String tmpfs = docker.getTmpfsSize() == null ? "64m" : docker.getTmpfsSize();
    List<String> argv = new ArrayList<>();
    argv.add(binary());
    argv.add("run");
    argv.add("--rm");
    argv.add("--name");
    argv.add(name);
    argv.add("--read-only");
    argv.add("--tmpfs");
    argv.add("/tmp:rw,noexec,nosuid,size=" + tmpfs);
    argv.add("--cap-drop=ALL");
    argv.add("--security-opt=no-new-privileges");
    argv.add("--cpus=" + docker.getCpus());
    argv.add("--memory=" + docker.getMemory());
    argv.add("--pids-limit=" + docker.getPidsLimit());
    argv.add("--user=" + docker.getUser());
    argv.add("--network=" + network);
    argv.add("-v");
    argv.add(workspace + ":/workspace:rw");
    argv.add("-w");
    argv.add("/workspace");
    argv.add(image);
    if (command != null) {
      argv.addAll(command);
    }
    return List.copyOf(argv);
  }

  private void cleanup(String binary, String name) {
    try {
      launcher.start(List.of(binary, "kill", name), null);
    } catch (IOException ignored) {
      // 容器可能已经退出；下一步 rm -f 仍会清掉名字。
    }
    try {
      launcher.start(List.of(binary, "rm", "-f", name), null);
    } catch (IOException ignored) {
      // 收尾失败不能反过来掩盖命令本身的超时或中断。
    }
  }

  private ContainerSandboxProperties.Docker docker() {
    ContainerSandboxProperties.Docker docker = properties == null ? null : properties.getDocker();
    return docker == null ? new ContainerSandboxProperties.Docker() : docker;
  }

  private String binary() {
    String binary = docker().getBinary();
    if (binary == null || binary.isBlank()) {
      return "docker";
    }
    return binary.trim();
  }

  @SuppressFBWarnings(
      value = "PREDICTABLE_RANDOM",
      justification =
          "容器名只用来避免同机 docker name 冲突，不是访问凭证（同 WorkOrderIds 口径）。"
              + "SecureRandom.nextBytes 会在 synchronized 里做阻塞 IO，钉住 JDK 21 虚拟线程。"
              + "撤销条件：一旦把容器名当作不可猜测的安全边界，必须改用安全随机源。")
  private static String containerName() {
    byte[] bytes = new byte[4];
    ThreadLocalRandom.current().nextBytes(bytes);
    StringBuilder name = new StringBuilder("qos-run-");
    for (byte value : bytes) {
      int unsigned = value & 0xff;
      name.append(HEX[unsigned >>> 4]);
      name.append(HEX[unsigned & 0x0f]);
    }
    return name.toString();
  }

  /**
   * 禁止把宿主根、docker socket 和伪文件系统挂进容器。
   *
   * <p>先看逻辑路径再看真实路径：Windows 上 {@code Path.of("/etc").toAbsolutePath()} 会变成带盘符的目录， 提前剥掉盘符才能认出 {@code
   * /etc}。
   */
  static boolean forbidden(Path path) {
    if (path == null) {
      return true;
    }
    String normalized = normalize(path);
    return isBlocked(normalized);
  }

  private static boolean isBlocked(String normalized) {
    return "/".equals(normalized)
        || "/var/run/docker.sock".equals(normalized)
        || normalized.startsWith("/var/run/docker.sock/")
        || "/etc".equals(normalized)
        || normalized.startsWith("/etc/")
        || "/proc".equals(normalized)
        || normalized.startsWith("/proc/")
        || "/sys".equals(normalized)
        || normalized.startsWith("/sys/");
  }

  private static String normalize(Path path) {
    String text = path.toString().replace('\\', '/');
    if (hasDrivePrefix(text)) {
      text = text.substring(DRIVE_PREFIX_LENGTH);
    }
    if (!text.startsWith(ROOT)) {
      text = ROOT + text;
    }
    while (text.length() > 1 && text.endsWith(ROOT)) {
      text = text.substring(0, text.length() - 1);
    }
    return text;
  }

  private static boolean hasDrivePrefix(String text) {
    return text.length() >= DRIVE_PREFIX_LENGTH && text.charAt(1) == DRIVE_SEPARATOR;
  }

  private static ContainerSandboxException denied(String code, String message) {
    return new ContainerSandboxException(code, message);
  }
}

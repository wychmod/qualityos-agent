package com.qualityos.cli.update;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 托管 CLI 安装目录（默认 {@code ~/.qualityos-cli} 或 {@code $QUALITYOS_HOME}）。
 *
 * <p>通过不可变版本文件 {@code lib/releases/qualityos-boot-<ver>.jar} 与原子指针 {@code lib/current.txt}
 * 解耦升级与进程锁，保证 Windows/macOS/Linux 在自身运行 {@code qos-agent upgrade} 时均可无锁安全切换并支持一键回滚。
 */
public final class CliInstallHome {

  public static final String ENV_HOME = "QUALITYOS_HOME";
  public static final int MAX_RETAINED_RELEASES = 3;
  private static final String PARENT_SEGMENT = "..";

  private static final ObjectMapper JSON =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  private final Path root;

  public CliInstallHome(Path root) {
    this.root = root.toAbsolutePath().normalize();
  }

  /** 解析默认托管安装目录：优先 {@code QUALITYOS_HOME}，否则 {@code ~/.qualityos-cli}。 */
  public static CliInstallHome resolveDefault() {
    String envHome = System.getenv(ENV_HOME);
    if (envHome != null && !envHome.isBlank()) {
      return new CliInstallHome(Path.of(envHome.trim()));
    }
    String userHome = System.getProperty("user.home", ".");
    return new CliInstallHome(Path.of(userHome, ".qualityos-cli"));
  }

  public Path root() {
    return root;
  }

  public Path binDir() {
    return root.resolve("bin");
  }

  public Path libDir() {
    return root.resolve("lib");
  }

  public Path releasesDir() {
    return libDir().resolve("releases");
  }

  public Path currentPointerFile() {
    return libDir().resolve("current.txt");
  }

  public Path manifestFile() {
    return root.resolve("install-manifest.json");
  }

  public Path updateStateFile() {
    return root.resolve("update-state.json");
  }

  public Path bundledJavaBinary() {
    boolean windows = SemVer.asciiLower(System.getProperty("os.name", "")).contains("win");
    return root.resolve("runtime").resolve("bin").resolve(windows ? "java.exe" : "java");
  }

  /** 确保目录结构存在。 */
  public void ensureDirectories() throws IOException {
    Files.createDirectories(binDir());
    Files.createDirectories(releasesDir());
  }

  /** 构造受控的发行版 JAR 路径并校验不逃逸 {@code lib/releases}。 */
  public Path releaseJarPath(String version) {
    String safeVersion = SemVer.requireSafeVersionToken(version);
    Path target = releasesDir().resolve("qualityos-boot-" + safeVersion + ".jar").normalize();
    if (!target.startsWith(releasesDir())) {
      throw new IllegalArgumentException("发行包路径越界: " + version);
    }
    return target;
  }

  /** 读取当前激活的相对 JAR 路径（如 {@code releases/qualityos-boot-0.2.0.jar}）。 */
  public Optional<String> readCurrentPointer() {
    Path pointer = currentPointerFile();
    if (!Files.isRegularFile(pointer)) {
      return Optional.empty();
    }
    try {
      String line = Files.readString(pointer, StandardCharsets.UTF_8).trim();
      if (line.isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(line);
    } catch (IOException ignored) {
      return Optional.empty();
    }
  }

  /** 原子更新 {@code lib/current.txt} 指针。 */
  public void writeCurrentPointer(String relativeJarPath) throws IOException {
    ensureDirectories();
    String normalized = relativeJarPath.replace('\\', '/').trim();
    if (normalized.isEmpty() || normalized.contains(PARENT_SEGMENT)) {
      throw new IllegalArgumentException("非法指针路径: " + relativeJarPath);
    }
    Path resolved = libDir().resolve(normalized).normalize();
    if (!resolved.startsWith(libDir())) {
      throw new IllegalArgumentException("指针越界: " + relativeJarPath);
    }
    atomicWriteString(currentPointerFile(), normalized + "\n");
  }

  /** 列出 {@code lib/releases/} 中已缓存的发行版 JAR（按最后修改时间倒序）。 */
  public List<Path> listCachedReleaseJars() {
    Path dir = releasesDir();
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    try (Stream<Path> stream = Files.list(dir)) {
      return stream
          .filter(Files::isRegularFile)
          .filter(
              p -> {
                Path name = p.getFileName();
                return name != null && name.toString().endsWith(".jar");
              })
          .sorted(Comparator.comparingLong(CliInstallHome::lastModifiedSafe).reversed())
          .toList();
    } catch (IOException ignored) {
      return List.of();
    }
  }

  /** 保留最近 N 个历史发行包与当前激活包，清理多余旧包（删除被 Windows 锁住的旧文件失败时静默跳过）。 */
  public void pruneOldReleases(Path activeJar, int keepCount) {
    List<Path> jars = listCachedReleaseJars();
    Path normalizedActive = activeJar == null ? null : activeJar.toAbsolutePath().normalize();
    int kept = 0;
    for (Path jar : jars) {
      Path normalized = jar.toAbsolutePath().normalize();
      if (normalized.equals(normalizedActive) || kept < keepCount) {
        kept++;
        continue;
      }
      try {
        Files.deleteIfExists(normalized);
      } catch (IOException ignored) {
        // 旧包若仍被其他终端进程占用，下次升级再清理。
      }
    }
  }

  public Optional<InstallManifest> readManifest() {
    Path file = manifestFile();
    if (!Files.isRegularFile(file)) {
      return Optional.empty();
    }
    try {
      return Optional.of(JSON.readValue(file.toFile(), InstallManifest.class));
    } catch (IOException ignored) {
      return Optional.empty();
    }
  }

  public void writeManifest(InstallManifest manifest) throws IOException {
    ensureDirectories();
    atomicWriteString(manifestFile(), JSON.writeValueAsString(manifest) + "\n");
  }

  public Optional<UpdateState> readUpdateState() {
    Path file = updateStateFile();
    if (!Files.isRegularFile(file)) {
      return Optional.empty();
    }
    try {
      return Optional.of(JSON.readValue(file.toFile(), UpdateState.class));
    } catch (IOException ignored) {
      return Optional.empty();
    }
  }

  public void writeUpdateState(UpdateState state) throws IOException {
    ensureDirectories();
    atomicWriteString(updateStateFile(), JSON.writeValueAsString(state) + "\n");
  }

  /** 查找可回滚的上一个历史版本相对路径。 */
  public Optional<Path> findPreviousReleaseJar() {
    Optional<InstallManifest> manifest = readManifest();
    if (manifest.isPresent()
        && manifest.get().previousJar() != null
        && !manifest.get().previousJar().isBlank()) {
      Path candidate = libDir().resolve(manifest.get().previousJar()).normalize();
      if (candidate.startsWith(libDir()) && Files.isRegularFile(candidate)) {
        return Optional.of(candidate);
      }
    }
    String current = readCurrentPointer().orElse("");
    Path currentResolved = current.isEmpty() ? null : libDir().resolve(current).normalize();
    List<Path> candidates = new ArrayList<>(listCachedReleaseJars());
    for (Path jar : candidates) {
      if (!jar.toAbsolutePath().normalize().equals(currentResolved)) {
        return Optional.of(jar);
      }
    }
    return Optional.empty();
  }

  /** 原子写文本文件（写同目录临时文件后重命名替换）。 */
  @SuppressFBWarnings(
      value = "PATH_TRAVERSAL_IN",
      justification = "所有目标路径均在 CliInstallHome 内部基于受控常量或边界校验构造。")
  public static void atomicWriteString(Path target, String content) throws IOException {
    Path normalized = target.toAbsolutePath().normalize();
    Path parent = Objects.requireNonNull(normalized.getParent(), "target parent must not be null");
    Path fileName =
        Objects.requireNonNull(normalized.getFileName(), "target fileName must not be null");
    Files.createDirectories(parent);
    Path tmp = Files.createTempFile(parent, fileName.toString() + ".", ".tmp");
    try {
      Files.writeString(tmp, content, StandardCharsets.UTF_8);
      moveReplacing(tmp, normalized);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  /** 尽量走原子移动；跨文件系统或 Windows 兼容性退化为普通替换移动。 */
  public static void moveReplacing(Path source, Path target) throws IOException {
    try {
      Files.move(
          source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException ignored) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static long lastModifiedSafe(Path path) {
    try {
      return Files.getLastModifiedTime(path).toMillis();
    } catch (IOException ignored) {
      return 0L;
    }
  }

  /** 本地安装清单记录。 */
  public record InstallManifest(
      String version,
      String channel,
      String repo,
      String activeJar,
      String previousJar,
      String sha256,
      String installedAt) {}

  /** 非阻塞更新检查状态缓存。 */
  public record UpdateState(
      String latestVersion, String channel, String repo, String releaseUrl, String checkedAt) {}
}

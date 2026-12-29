package com.qualityos.storage.artifact;

import com.qualityos.core.artifact.ArtifactBlobStore;
import com.qualityos.core.artifact.ArtifactStorageException;
import com.qualityos.core.artifact.TestEvidence;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Objects;

/**
 * 本地受管证据存储（PRD-Q05 / FR-006 默认后端）。
 *
 * <p>字节落在 {@code <workspace.root>/artifacts/test-evidence/} 下，与 034 的 {@code TEST_EVIDENCE} 受管根
 * <b>同一个目录</b>——证据登记行与受管文件必须能被 034 的读取 / 定位路径找到，换个根就会变成「登记了但打不开」。
 *
 * <p>{@code key} 是相对该根的路径，因此<b>必须</b>做包含性校验（拒绝绝对路径、盘符、{@code ..} 段、连续分隔符与 NUL）， 否则一次 {@code key =
 * "../../../etc/passwd"} 就能把证据写到工作区外。
 *
 * <p>写入顺序是「临时文件 → 原子改名 → 流式回算摘要」：先写临时文件让读取方永远看不到半截内容（同文件系统内重命名是原子的），
 * 摘要则从<b>真正落盘</b>的字节重算，而不是信任调用方传进来的那一份。
 *
 * <p>本类<b>不</b>加 {@code @Transactional}：文件 I/O 不占数据库连接，也不在事务里等磁盘。
 */
public final class LocalManagedBlobStore implements ArtifactBlobStore {

  private static final String ROOT_SEGMENT = "test-evidence";

  private static final String ARTIFACTS_SEGMENT = "artifacts";
  private static final int BUFFER_BYTES = 64 * 1024;

  private final Path root;

  /**
   * @param workspaceRoot 工作区根（会被规范化成绝对路径）
   */
  public LocalManagedBlobStore(Path workspaceRoot) {
    Objects.requireNonNull(workspaceRoot, "workspaceRoot 不能为空");
    this.root =
        workspaceRoot.toAbsolutePath().normalize().resolve(ARTIFACTS_SEGMENT).resolve(ROOT_SEGMENT);
  }

  /** 本后端实际使用的受管根（测试用来断言文件落点）。 */
  public Path root() {
    return root;
  }

  @Override
  public String backend() {
    return TestEvidence.BACKEND_LOCAL;
  }

  @Override
  public PutResult put(String key, byte[] content, String contentType) {
    if (content == null) {
      throw new ArtifactStorageException("证据内容不能为空");
    }
    Path target = requireWithinRoot(key);
    Path parent = target.getParent();
    if (parent == null) {
      throw new ArtifactStorageException("证据对象键非法");
    }
    try {
      Files.createDirectories(parent);
      Path temporary = Files.createTempFile(parent, ".ev-", ".tmp");
      try {
        Files.write(temporary, content);
        Files.move(
            temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(temporary);
      }
      return fingerprint(target);
    } catch (IOException failure) {
      throw new ArtifactStorageException("证据落盘失败", failure);
    }
  }

  @Override
  public InputStream get(String key) {
    Path target = requireExistingObject(key);
    try {
      return Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS);
    } catch (IOException failure) {
      throw new ArtifactStorageException("证据读取失败", failure);
    }
  }

  @Override
  public BlobMetadata head(String key) {
    Path target = requireWithinRoot(key);
    if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try {
      return new BlobMetadata(Files.size(target), Files.probeContentType(target));
    } catch (IOException failure) {
      throw new ArtifactStorageException("证据元数据读取失败", failure);
    }
  }

  /** 本地后端没有预签名概念：返回 {@code null} 让调用方回落到自己的下载端点。 */
  @Override
  public String presign(String key, Duration ttl) {
    return null;
  }

  @Override
  public boolean delete(String key) {
    Path target = requireWithinRoot(key);
    try {
      return Files.deleteIfExists(target);
    } catch (IOException failure) {
      throw new ArtifactStorageException("证据删除失败", failure);
    }
  }

  /** 目标必须存在、是普通文件、且真实父目录仍在受管根内（软链一律不算）。 */
  private Path requireExistingObject(String key) {
    Path target = requireWithinRoot(key);
    if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(target)) {
      throw new ArtifactStorageException("证据对象不存在");
    }
    Path parent = target.getParent();
    if (parent == null) {
      throw new ArtifactStorageException("证据对象键非法");
    }
    try {
      Path realRoot = Files.exists(root) ? root.toRealPath() : root;
      Path parentReal = parent.toRealPath();
      if (!parentReal.startsWith(realRoot)) {
        throw new ArtifactStorageException("证据对象越出受管根");
      }
    } catch (IOException failure) {
      throw new ArtifactStorageException("证据路径不可核实", failure);
    }
    return target;
  }

  /** 对象键形状校验：绝对路径、回溯段、连续分隔符、盘符与 NUL 一律拒绝。 */
  static boolean isUnsafeKey(String key) {
    String normalized = key.replace('\\', '/');
    return normalized.startsWith("/")
        || normalized.contains("//")
        || normalized.contains("..")
        || normalized.contains(":")
        || normalized.indexOf('\u0000') >= 0;
  }

  private Path requireWithinRoot(String key) {
    if (key == null || key.isBlank()) {
      throw new ArtifactStorageException("证据对象键不能为空");
    }
    if (isUnsafeKey(key)) {
      throw new ArtifactStorageException("证据对象键非法");
    }
    String normalizedKey = key.replace('\\', '/');
    Path target = root.resolve(normalizedKey).normalize();
    if (!target.startsWith(root)) {
      throw new ArtifactStorageException("证据对象键越出受管根");
    }
    return target;
  }

  /** 流式摘要 + 字节数：大证据不整读进内存（一次 200 MB 的 Allure 包不该把 JVM 的堆撑穿）。 */
  private static PutResult fingerprint(Path target) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new ArtifactStorageException("SHA-256 不可用", failure);
    }
    long total = 0L;
    byte[] buffer = new byte[BUFFER_BYTES];
    try (InputStream input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
      int read;
      while ((read = input.read(buffer)) >= 0) {
        digest.update(buffer, 0, read);
        total += read;
      }
    }
    byte[] hash = digest.digest();
    StringBuilder hex = new StringBuilder(hash.length * 2);
    for (byte value : hash) {
      hex.append(Character.forDigit((value >> 4) & 0xF, 16));
      hex.append(Character.forDigit(value & 0xF, 16));
    }
    return new PutResult(total, hex.toString());
  }
}

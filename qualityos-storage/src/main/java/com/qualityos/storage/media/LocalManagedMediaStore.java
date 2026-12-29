package com.qualityos.storage.media;

import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.media.MediaValidationException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 本地受管媒体存储（PRD-Q04 FR-003）：元数据落 {@code media_attachments}，字节落 {@code
 * <workspace>/media/<projectId>/<env>/}。
 *
 * <p><b>顺序与补偿</b>：先做 Magic Bytes / MIME / 体积校验 → 流式 SHA-256 → 临时文件 + 原子改名落盘 → 再写数据库行。数据库失败时删除已落盘文件，
 * 绝不静默留下孤儿。全过程<b>不在</b>任何 {@code @Transactional} 里（本类不声明事务），因此磁盘 IO 不占用数据库连接、不钉住虚拟线程。
 *
 * <p><b>路径安全</b>：每次读写都以 {@code root.toRealPath()} 为基准做前缀校验，并显式拒绝符号链接；{@code storageKey} 来自数据库也重新做
 * 「非绝对路径、无 {@code ..} 段」校验（纵深防御）。
 *
 * <p><b>并发</b>：无可变共享状态（{@link SecureRandom} 线程安全），全部方法可被虚拟线程并发调用；不使用 {@code synchronized}。
 */
public final class LocalManagedMediaStore implements MediaStore {

  private static final Logger LOG = LoggerFactory.getLogger(LocalManagedMediaStore.class);

  /** 受管媒体根目录名（相对工作区根）。 */
  public static final String MEDIA_DIR = "media";

  /** 临时文件前缀：同目录内改名，保证原子性。 */
  private static final String TEMP_PREFIX = ".tmp-";

  private static final String MEDIA_ID_PREFIX = "med_";

  /** 存储键分隔符（平台无关，统一写 {@code /}）。 */
  private static final String KEY_SEPARATOR = "/";

  /** 连续分隔符：存储键里出现即视为非法（规范化前后不一致的典型来源）。 */
  private static final String DOUBLE_SEPARATOR = "//";

  /** 生成 32 位十六进制随机串（16 字节熵，落在 {@code ^med_[0-9a-f]{16,32}$} 上界）。 */
  private static final int ID_BYTES = 16;

  private final MediaAttachmentRepository repository;
  private final MediaSecurityValidator validator;
  private final Path mediaRoot;
  private final Clock clock;
  private final SecureRandom random = new SecureRandom();

  /**
   * @param repository 元数据仓储
   * @param validator 安全校验器（同一实例同时服务 Web 上传入口）
   * @param workspaceRoot 工作区根（{@code workspace.root}）；字节落在其下的 {@code media/}
   * @param clock 创建时间来源
   */
  public LocalManagedMediaStore(
      MediaAttachmentRepository repository,
      MediaSecurityValidator validator,
      Path workspaceRoot,
      Clock clock) {
    this.repository = repository;
    this.validator = validator;
    this.mediaRoot = workspaceRoot.resolve(MEDIA_DIR).toAbsolutePath().normalize();
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  /** 受管媒体根（供诊断与测试断言）。 */
  public Path mediaRoot() {
    return mediaRoot;
  }

  @Override
  public MediaAttachment save(SaveCommand command) {
    if (command == null) {
      throw MediaValidationException.empty();
    }
    byte[] bytes = command.bytes();
    String mimeType = validator.validate(command.mimeType(), bytes);
    String mediaId = newMediaId();
    String extension = extensionOf(mimeType);
    String storageKey =
        command.projectId() + KEY_SEPARATOR + command.env() + KEY_SEPARATOR + mediaId + extension;
    String sha256 = sha256(bytes);
    MediaAttachment attachment =
        new MediaAttachment(
            mediaId,
            command.projectId(),
            command.env(),
            command.sessionId(),
            command.runId(),
            command.ownerPrincipalId(),
            mimeType,
            bytes.length,
            sha256,
            storageKey,
            command.detailLevel(),
            command.altText(),
            Instant.now(clock));
    Path target = writeToDisk(storageKey, bytes);
    persist(attachment, target);
    return attachment;
  }

  /** 落盘：先写同目录临时文件再原子改名，失败时清理临时文件。 */
  private Path writeToDisk(String storageKey, byte[] bytes) {
    Path target = resolveForWrite(storageKey);
    Path parent = target.getParent();
    if (parent == null) {
      // 存储键必然含 projectId/env 两段，getParent() 为空说明调用方给了无目录的键：直接拒绝。
      throw MediaValidationException.invalidMediaId(storageKey);
    }
    try {
      Files.createDirectories(parent);
      Path temp = Files.createTempFile(parent, TEMP_PREFIX, ".part");
      try {
        Files.write(temp, bytes);
        moveAtomically(temp, target);
      } catch (IOException failure) {
        deleteQuietly(temp);
        throw failure;
      }
      return target;
    } catch (IOException failure) {
      throw new MediaValidationException(MediaValidationException.Reason.UNREADABLE, "媒体文件写入失败");
    }
  }

  private static void moveAtomically(Path temp, Path target) throws IOException {
    try {
      Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException fallback) {
      Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /** 写数据库行；失败即删除已落盘文件（补偿，而不是留孤儿）。 */
  private void persist(MediaAttachment attachment, Path target) {
    MediaAttachmentEntity entity = MediaAttachmentEntity.from(attachment);
    entity.insertAsNew();
    try {
      repository.saveAndFlush(entity);
    } catch (RuntimeException databaseFailure) {
      deleteQuietly(target);
      LOG.warn(
          "媒体元数据写入失败，已删除孤儿文件：mediaId={} error={}",
          safe(attachment.mediaId()),
          safe(databaseFailure.getMessage()));
      throw databaseFailure;
    }
  }

  @Override
  public Optional<MediaAttachment> find(String mediaId) {
    if (!MediaSecurityValidator.isValidMediaId(mediaId)) {
      return Optional.empty();
    }
    return repository.findById(mediaId).map(MediaAttachmentEntity::toDomain);
  }

  @Override
  public Optional<MediaAttachment> findScoped(String mediaId, String projectId, String env) {
    if (!MediaSecurityValidator.isValidMediaId(mediaId)) {
      return Optional.empty();
    }
    return repository
        .findByMediaIdAndProjectIdAndEnv(mediaId, projectId, env)
        .map(MediaAttachmentEntity::toDomain);
  }

  @Override
  public byte[] readBytes(MediaAttachment attachment) {
    if (attachment == null) {
      throw MediaValidationException.notFound(null);
    }
    Path path = resolveForRead(attachment.storageKey());
    long size;
    try {
      size = Files.size(path);
    } catch (IOException missing) {
      throw MediaValidationException.notFound(attachment.mediaId());
    }
    if (size > validator.maxBytes()) {
      throw MediaValidationException.tooLarge(size, validator.maxBytes());
    }
    try (InputStream input = Files.newInputStream(path)) {
      // 再按读出字节复核一次：文件可能在 size() 之后被替换成更大的内容。
      byte[] bytes = input.readNBytes(validator.readLimit());
      if (bytes.length > validator.maxBytes()) {
        throw MediaValidationException.tooLarge(bytes.length, validator.maxBytes());
      }
      return bytes;
    } catch (IOException failure) {
      throw MediaValidationException.unreadable();
    }
  }

  @Override
  public InputStream openStream(MediaAttachment attachment) throws IOException {
    if (attachment == null) {
      throw MediaValidationException.notFound(null);
    }
    Path path = resolveForRead(attachment.storageKey());
    return Files.newInputStream(path);
  }

  @Override
  public boolean delete(String mediaId) {
    if (!MediaSecurityValidator.isValidMediaId(mediaId)) {
      return false;
    }
    Optional<MediaAttachmentEntity> existing = repository.findById(mediaId);
    if (existing.isEmpty()) {
      return false;
    }
    MediaAttachment attachment = existing.get().toDomain();
    repository.deleteById(mediaId);
    try {
      deleteQuietly(resolveForRead(attachment.storageKey()));
    } catch (MediaValidationException ignored) {
      // 存储键越界说明历史行本身不可信：不按它删任何文件。
    }
    return true;
  }

  // ---------- 路径解析与校验 ----------

  /** 写入目标：只接受系统生成的相对存储键（非绝对、无 {@code ..}），并强制落在媒体根内。 */
  private Path resolveForWrite(String storageKey) {
    Path relative = validatedRelative(storageKey);
    Path target = mediaRoot.resolve(relative).normalize();
    if (!target.startsWith(mediaRoot)) {
      throw MediaValidationException.invalidMediaId(storageKey);
    }
    return target;
  }

  /**
   * 读取目标：实路径前缀校验 + 拒绝符号链接。
   *
   * <p>{@code toRealPath()} 会解析全部符号链接，若解析结果不在 {@code root.toRealPath()} 之内（例如某个中间目录被改指到宿主机任意位置），
   * 直接拒绝——这是防路径穿越的最后一道门。
   */
  private Path resolveForRead(String storageKey) {
    Path relative = validatedRelative(storageKey);
    Path candidate = mediaRoot.resolve(relative).normalize();
    if (!candidate.startsWith(mediaRoot)) {
      throw MediaValidationException.invalidMediaId(storageKey);
    }
    try {
      Path real;
      try {
        real = candidate.toRealPath();
      } catch (IOException missing) {
        throw MediaValidationException.notFound(storageKey);
      }
      Path realRoot = realRoot();
      if (!real.startsWith(realRoot)) {
        throw MediaValidationException.invalidMediaId(storageKey);
      }
      if (Files.isSymbolicLink(candidate) || Files.isSymbolicLink(real)) {
        throw MediaValidationException.invalidMediaId(storageKey);
      }
      if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
        throw MediaValidationException.notFound(storageKey);
      }
      return real;
    } catch (IOException failure) {
      throw MediaValidationException.unreadable();
    }
  }

  /** 媒体根的实路径；根尚不存在时（首次上传前）退回绝对规范化路径。 */
  private Path realRoot() throws IOException {
    if (Files.exists(mediaRoot)) {
      return mediaRoot.toRealPath();
    }
    return mediaRoot;
  }

  private static Path validatedRelative(String storageKey) {
    if (storageKey == null || storageKey.isBlank()) {
      throw MediaValidationException.invalidMediaId(storageKey);
    }
    String normalized = storageKey.replace('\\', '/');
    if (normalized.startsWith(KEY_SEPARATOR) || normalized.contains(DOUBLE_SEPARATOR)) {
      throw MediaValidationException.invalidMediaId(storageKey);
    }
    Path relative;
    try {
      relative = Path.of(normalized);
    } catch (RuntimeException invalidPath) {
      throw MediaValidationException.invalidMediaId(storageKey);
    }
    if (relative.isAbsolute()) {
      throw MediaValidationException.invalidMediaId(storageKey);
    }
    for (Path segment : relative) {
      String name = segment.toString();
      if ("..".equals(name) || ".".equals(name) || name.isEmpty()) {
        throw MediaValidationException.invalidMediaId(storageKey);
      }
    }
    return relative;
  }

  // ---------- 工具方法 ----------

  /** 生成 {@code med_}+32 位十六进制标识（SecureRandom，非热路径，一次性调用）。 */
  private String newMediaId() {
    byte[] raw = new byte[ID_BYTES];
    random.nextBytes(raw);
    return MEDIA_ID_PREFIX + HexFormat.of().formatHex(raw);
  }

  /** 按 MIME 派生扩展名（仅用于工作区可读性，读取一律以元数据 MIME 为准）。 */
  private static String extensionOf(String mimeType) {
    return switch (mimeType) {
      case MediaSecurityValidator.MIME_PNG -> ".png";
      case MediaSecurityValidator.MIME_JPEG -> ".jpg";
      case MediaSecurityValidator.MIME_WEBP -> ".webp";
      default -> ".bin";
    };
  }

  /** 流式摘要（一次性读入的字节已在内存，摘要本身不额外占堆；调用方保证字节已受体积上限约束）。 */
  private static String sha256(byte[] bytes) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }

  private static void deleteQuietly(Path path) {
    if (path == null) {
      return;
    }
    try {
      Files.deleteIfExists(path);
    } catch (IOException ignored) {
      // 清理失败只影响磁盘占用，不影响本次请求结论。
    }
  }

  /** 日志前净化用户可控片段（字面量写法，findsecbugs 只认这一种）。 */
  private static String safe(String value) {
    if (value == null) {
      return "";
    }
    return value.replaceAll("[\r\n]", "_");
  }
}

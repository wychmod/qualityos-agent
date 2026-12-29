package com.qualityos.storage.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.qualityos.core.media.MediaAttachment;
import com.qualityos.core.media.MediaSecurityValidator;
import com.qualityos.core.media.MediaStore;
import com.qualityos.core.media.MediaValidationException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * PRD-Q04 / T005：V26 双轨迁移与 {@link LocalManagedMediaStore} 的存储契约。
 *
 * <p>钉住四件事：
 *
 * <ol>
 *   <li>SQLite 档 {@code media_attachments} 列齐全、{@code created_at} 为 INTEGER、三个索引存在；
 *   <li>合法 PNG 往返：{@code mediaId} 命中 {@code ^med_[0-9a-f]{16,32}$}、SHA-256 与原文一致、字节可原样回读；
 *   <li>伪造 PNG（脚本头）/ 超限体积 / 路径穿越的 {@code storageKey} 一律拒绝，且失败时不留下孤儿文件；
 *   <li>PostgreSQL 档脚本同构：{@code created_at TIMESTAMPTZ}、{@code session_id VARCHAR(255)}，不含 BIGINT
 *       时间列。
 * </ol>
 */
@SpringBootTest(classes = com.qualityos.storage.StorageTestApplication.class)
class LocalManagedMediaStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDb("qualityos-v26-media-");

  /** 最小合法 PNG 头 + 少量负载（只需 Magic Bytes 正确，不要求可解码）。 */
  static final byte[] VALID_PNG =
      concat(
          new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A},
          "png-body".getBytes(StandardCharsets.US_ASCII));

  /** 声称 .png 的纯文本脚本：魔数不对，必须 400。 */
  static final byte[] SPOOFED_PNG = "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8);

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  @Autowired private DataSource dataSource;
  @Autowired private MediaAttachmentRepository repository;

  /** 每个用例独立媒体根：断言「没留孤儿文件」时不能与其它用例互相污染。 */
  @TempDir private Path workspace;

  private LocalManagedMediaStore store;

  @BeforeEach
  void setUp() {
    store =
        new LocalManagedMediaStore(
            repository,
            new MediaSecurityValidator(),
            workspace,
            Clock.fixed(Instant.parse("2026-12-29T01:02:03Z"), ZoneOffset.UTC));
  }

  @Test
  @DisplayName("V26 SQLite：列齐全、created_at 为 INTEGER、三个索引存在")
  void sqliteSchemaHasExpectedColumnsAndIndexes() throws Exception {
    assertThat(columnsOf(dataSource, "media_attachments"))
        .containsExactlyInAnyOrder(
            "media_id",
            "project_id",
            "env",
            "session_id",
            "run_id",
            "owner_principal_id",
            "mime_type",
            "size_bytes",
            "sha256",
            "storage_key",
            "detail_level",
            "alt_text",
            "created_at");
    assertThat(columnTypeOf(dataSource, "media_attachments", "created_at"))
        .as("SQLite 档时间列必须是 INTEGER 毫秒")
        .isEqualToIgnoringCase("INTEGER");
    assertThat(indexesOf(dataSource, "media_attachments"))
        .contains(
            "idx_media_attachments_project_env",
            "idx_media_attachments_session",
            "idx_media_attachments_run");
  }

  @Test
  @DisplayName("PostgreSQL V26 脚本同构：created_at TIMESTAMPTZ、session_id VARCHAR(255)，无 BIGINT 时间列")
  void postgresqlV26SqlParity() throws Exception {
    String sql = readMigration("/db/migration/postgresql/V26__media_attachments.sql");
    assertThat(sql)
        .contains("CREATE TABLE IF NOT EXISTS media_attachments")
        .contains("session_id         VARCHAR(255)")
        .contains("TIMESTAMPTZ")
        .contains("idx_media_attachments_project_env")
        .contains("idx_media_attachments_session")
        .contains("idx_media_attachments_run");
    // 铁律：时间列禁止用 BIGINT 存时间戳。
    assertThat(sql).doesNotContain("created_at         BIGINT");
    // detail_level / alt_text 就地建在 V26 内（不拆 V27：V27 留给 Q05 的异步长任务迁移）。
    assertThat(sql)
        .contains("detail_level")
        .contains("alt_text")
        .contains("VARCHAR(16)")
        .contains("VARCHAR(512)");
  }

  @Test
  @DisplayName("V26：detailLevel / altText 随附件持久化并在引用时回填")
  void detailLevelAndAltTextRoundTrip() {
    MediaAttachment saved =
        store.save(
            new MediaStore.SaveCommand(
                VALID_PNG, "image/png", "order", "fat", null, null, "alice", "HIGH", "登录按钮截图"));

    assertThat(saved.detailLevel()).isEqualTo("high");
    assertThat(saved.altText()).isEqualTo("登录按钮截图");
    MediaAttachment reloaded = store.find(saved.mediaId()).orElseThrow();
    assertThat(reloaded.detailLevel()).isEqualTo("high");
    assertThat(reloaded.altText()).isEqualTo("登录按钮截图");
    assertThat(reloaded.toImagePart().detailLevel()).isEqualTo("high");
    assertThat(reloaded.toImagePart().altText()).isEqualTo("登录按钮截图");

    // 旧行 / 未指定时回落 auto 与空串。
    MediaAttachment defaults = store.save(command(VALID_PNG, "image/png"));
    assertThat(defaults.detailLevel()).isEqualTo("auto");
    assertThat(defaults.altText()).isEmpty();
  }

  @Test
  @DisplayName("合法 PNG 往返：mediaId 合规、SHA-256 与原文一致、字节可原样回读")
  void validPngRoundTrip() {
    MediaAttachment saved = store.save(command(VALID_PNG, "image/png"));

    assertThat(saved.mediaId()).matches("^med_[0-9a-f]{16,32}$");
    assertThat(saved.mimeType()).isEqualTo("image/png");
    assertThat(saved.sizeBytes()).isEqualTo(VALID_PNG.length);
    assertThat(saved.sha256()).hasSize(64);
    assertThat(saved.createdAt()).isEqualTo(Instant.parse("2026-12-29T01:02:03Z"));
    assertThat(saved.storageKey()).startsWith("order/fat/").endsWith(".png");

    // 数据库只存元数据：结果行里字节数为轻量整数，没有任何 Base64 列。
    assertThat(repository.findById(saved.mediaId())).isPresent();

    MediaAttachment reloaded = store.find(saved.mediaId()).orElseThrow();
    assertThat(reloaded.sha256()).isEqualTo(saved.sha256());
    assertThat(store.readBytes(reloaded)).isEqualTo(VALID_PNG);

    // 作用域查询：同项目同环境命中，跨项目 / 跨环境查不到。
    assertThat(store.findScoped(saved.mediaId(), "order", "fat")).isPresent();
    assertThat(store.findScoped(saved.mediaId(), "payment", "fat")).isEmpty();
    assertThat(store.findScoped(saved.mediaId(), "order", "uat")).isEmpty();
    assertThat(store.findScoped("med_0000000000000000", "order", "fat")).isEmpty();

    assertThat(store.delete(saved.mediaId())).isTrue();
    assertThat(store.find(saved.mediaId())).isEmpty();
  }

  @Test
  @DisplayName("伪造 PNG（脚本头）→ 400 且不落库、不留文件")
  void spoofedPngIsRejectedAndLeavesNothing() {
    long before = countRows();
    assertThatThrownBy(() -> store.save(command(SPOOFED_PNG, "image/png")))
        .isInstanceOf(MediaValidationException.class)
        .extracting(error -> ((MediaValidationException) error).reason())
        .isEqualTo(MediaValidationException.Reason.MAGIC_BYTES_MISMATCH);
    assertThat(countRows()).isEqualTo(before);
    assertThat(mediaFiles()).isEmpty();
  }

  @Test
  @DisplayName("超过 maxBytes → 400 且不落库；非白名单 MIME → 400")
  void oversizedAndUnsupportedMimeAreRejected() {
    MediaSecurityValidator tiny = new MediaSecurityValidator(8, 8);
    LocalManagedMediaStore strict =
        new LocalManagedMediaStore(repository, tiny, workspace, Clock.systemUTC());

    assertThatThrownBy(() -> strict.save(command(VALID_PNG, "image/png")))
        .isInstanceOf(MediaValidationException.class)
        .extracting(error -> ((MediaValidationException) error).reason())
        .isEqualTo(MediaValidationException.Reason.TOO_LARGE);

    assertThatThrownBy(() -> store.save(command(VALID_PNG, "image/gif")))
        .isInstanceOf(MediaValidationException.class)
        .extracting(error -> ((MediaValidationException) error).reason())
        .isEqualTo(MediaValidationException.Reason.UNSUPPORTED_MIME);
  }

  @Test
  @DisplayName("写入侧符号链接防护：env 目录被替换成软链时拒绝写盘，绝不把文件写到媒体根之外")
  void writeRefusesSymlinkedParentDirectory() throws IOException {
    // 先正常落一张图，确保 media/<project>/ 已建好。
    MediaAttachment first = store.save(command(VALID_PNG, "image/png"));
    assertThat(first.mediaId()).isNotBlank();

    Path projectDir = workspace.resolve("media").resolve("order");
    Path envDir = projectDir.resolve("fat");
    // 把 env 目录换成一个指向系统临时目录的符号链接（模拟本地改写者/被授权的工具造出的 junction）。
    deleteRecursively(envDir);
    Path outside = Files.createTempDirectory("q04-outside-");
    boolean linked = true;
    try {
      Files.createSymbolicLink(envDir, outside);
    } catch (IOException | UnsupportedOperationException notPermitted) {
      // Windows 上无创建软链权限时跳过（不把环境限制当成代码缺陷）。
      linked = false;
    }
    if (!linked) {
      return;
    }
    try {
      long rowsBefore = countRows();
      assertThatThrownBy(() -> store.save(command(VALID_PNG, "image/png")))
          .isInstanceOf(MediaValidationException.class)
          .extracting(error -> ((MediaValidationException) error).reason())
          .isIn(
              MediaValidationException.Reason.INVALID_MEDIA_ID,
              MediaValidationException.Reason.UNREADABLE);
      // 关键断言：媒体根之外一个文件都没多出来。
      try (var files = Files.list(outside)) {
        assertThat(files.count()).isZero();
      }
      assertThat(countRows()).isEqualTo(rowsBefore);
    } finally {
      deleteRecursively(envDir);
      deleteRecursively(outside);
    }
  }

  private static void deleteRecursively(Path path) throws IOException {
    if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
      try (var children = Files.list(path)) {
        for (Path child : children.toList()) {
          deleteRecursively(child);
        }
      }
    }
    Files.deleteIfExists(path);
  }

  @Test
  @DisplayName("路径穿越 storageKey（../ 或绝对路径）→ 拒绝，绝不读到媒体根之外")
  void pathTraversalStorageKeyIsRejected() {
    MediaAttachment escape =
        new MediaAttachment(
            "med_0123456789abcdef",
            "order",
            "fat",
            null,
            null,
            null,
            "image/png",
            10,
            "0".repeat(64),
            "../../etc/passwd",
            Instant.EPOCH);
    assertThatThrownBy(() -> store.readBytes(escape))
        .isInstanceOf(MediaValidationException.class)
        .extracting(error -> ((MediaValidationException) error).reason())
        .isEqualTo(MediaValidationException.Reason.INVALID_MEDIA_ID);

    MediaAttachment absolute =
        new MediaAttachment(
            "med_0123456789abcdef",
            "order",
            "fat",
            null,
            null,
            null,
            "image/png",
            10,
            "0".repeat(64),
            "/etc/passwd",
            Instant.EPOCH);
    assertThatThrownBy(() -> store.readBytes(absolute))
        .isInstanceOf(MediaValidationException.class);
  }

  @Test
  @DisplayName("DB 保存失败时删除已落盘文件（补偿，不留孤儿）")
  void databaseFailureRemovesOrphanFile() {
    MediaAttachmentRepository failing = mock(MediaAttachmentRepository.class);
    when(failing.saveAndFlush(any(MediaAttachmentEntity.class)))
        .thenThrow(new IllegalStateException("模拟数据库故障"));
    LocalManagedMediaStore broken =
        new LocalManagedMediaStore(failing, new MediaSecurityValidator(), workspace, null);
    int filesBefore = mediaFiles().size();
    assertThatThrownBy(() -> broken.save(command(VALID_PNG, "image/png")))
        .isInstanceOf(IllegalStateException.class);
    assertThat(mediaFiles()).as("DB 失败必须删除已落盘的孤儿文件").hasSize(filesBefore);
  }

  private MediaStore.SaveCommand command(byte[] bytes, String mime) {
    return new MediaStore.SaveCommand(bytes, mime, "order", "fat", null, null, "alice");
  }

  private long countRows() {
    return repository.count();
  }

  private java.util.List<Path> mediaFiles() {
    Path root = workspace.resolve(LocalManagedMediaStore.MEDIA_DIR);
    if (!Files.exists(root)) {
      return java.util.List.of();
    }
    try (var stream = Files.walk(root)) {
      return stream.filter(Files::isRegularFile).toList();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static String readMigration(String resource) throws IOException {
    try (InputStream in = LocalManagedMediaStoreTest.class.getResourceAsStream(resource)) {
      assertThat(in).as("迁移脚本必须存在: %s", resource).isNotNull();
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static Set<String> columnsOf(DataSource ds, String table) throws Exception {
    Set<String> columns = new HashSet<>();
    try (Connection conn = ds.getConnection();
        Statement stmt = conn.createStatement();
        ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
      while (rs.next()) {
        columns.add(rs.getString("name"));
      }
    }
    return columns;
  }

  private static String columnTypeOf(DataSource ds, String table, String column) throws Exception {
    try (Connection conn = ds.getConnection();
        Statement stmt = conn.createStatement();
        ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
      while (rs.next()) {
        if (column.equals(rs.getString("name"))) {
          return rs.getString("type");
        }
      }
    }
    return "";
  }

  private static Set<String> indexesOf(DataSource ds, String table) throws Exception {
    Set<String> indexes = new HashSet<>();
    try (Connection conn = ds.getConnection();
        Statement stmt = conn.createStatement();
        ResultSet rs = stmt.executeQuery("PRAGMA index_list(" + table + ")")) {
      while (rs.next()) {
        indexes.add(rs.getString("name"));
      }
    }
    return indexes;
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] joined = new byte[first.length + second.length];
    System.arraycopy(first, 0, joined, 0, first.length);
    System.arraycopy(second, 0, joined, first.length, second.length);
    return joined;
  }

  private static String tempDb(String prefix) {
    try {
      Path file = Files.createTempFile(prefix, ".db");
      file.toFile().deleteOnExit();
      return file.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

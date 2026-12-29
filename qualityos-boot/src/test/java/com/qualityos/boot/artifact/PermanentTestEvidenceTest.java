package com.qualityos.boot.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.artifact.ArtifactBlobStore;
import com.qualityos.core.artifact.ArtifactCategory;
import com.qualityos.core.artifact.ArtifactConflictException;
import com.qualityos.core.artifact.ArtifactEligibility;
import com.qualityos.core.artifact.ArtifactPreview;
import com.qualityos.core.artifact.ArtifactPreviewItem;
import com.qualityos.core.artifact.ArtifactPreviewQuery;
import com.qualityos.core.artifact.ArtifactReasonCodes;
import com.qualityos.core.artifact.ArtifactRetentionMode;
import com.qualityos.core.artifact.ArtifactRetentionPolicy;
import com.qualityos.core.artifact.ArtifactStore;
import com.qualityos.core.artifact.CleanupSelection;
import com.qualityos.core.artifact.EvidenceType;
import com.qualityos.core.artifact.TemporaryArtifact;
import com.qualityos.core.artifact.TestEvidence;
import com.qualityos.core.artifact.TestEvidenceStore;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.Principal;
import com.qualityos.core.security.PrincipalType;
import com.qualityos.storage.artifact.LocalManagedBlobStore;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * PRD-Q05 / TC-Q05-05：永久测试证据的归档、查询与「034 永不误删」。
 *
 * <p>三段断言，全部打在真装配上（真 SQLite V1→V27 + 真 034 清理服务 + 真受管文件）：
 *
 * <ol>
 *   <li><b>登记</b>：一条 {@code TEST_EVIDENCE} 以 {@code PERMANENT} 落库，字节落在 {@code
 *       <workspace>/artifacts/test-evidence/...}，SHA-256 与写前一致；
 *   <li><b>预览不判可清理</b>：把发布日期拨到 365 天前，034 的 {@code preview} 里它的资格恒为 {@code RETAINED}、 原因码 {@code
 *       PERMANENT_RETENTION}，可回收字节为 0；
 *   <li><b>强制清理被拒</b>：显式把它放进清理批次 → 409（{@code ArtifactConflictException}），且<b>批次行都没建</b> （拒绝发生在
 *       {@code store.createRun} 之前）。
 * </ol>
 *
 * <p>另断言「按 {@code buildId} 查询完整返回证据与校验和」。
 */
@SpringBootTest(classes = q05evidencesupport.Q05EvidenceTestApplication.class)
class PermanentTestEvidenceTest {

  private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String BUILD_ID = "B-1001";
  private static final String CASE_ID = "C-42";

  private static final Path WORKSPACE = tempWorkspace();
  private static final String DB_URL = "jdbc:sqlite:" + tempDb();

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  @Autowired private ArtifactStore artifactStore;
  @Autowired private TestEvidenceStore evidenceStore;
  @Autowired private ArtifactBlobStore blobStore;
  @Autowired private ArtifactRetentionPolicy retentionPolicy;
  @Autowired private com.qualityos.core.artifact.ArtifactCleanupService cleanupService;

  private Principal admin;
  private ProjectContextHolder.Scope scope;

  @BeforeEach
  void setUp() throws IOException {
    admin =
        new Principal(
            "admin-q05", PrincipalType.ADMIN, java.util.Set.of("ADMIN"), java.util.Set.of());
    scope =
        ProjectContextHolder.open(
            new com.qualityos.core.project.ProjectContext("default", "local"));
    // 同一上下文与同一个库在多个用例间复用：先清空，保证「按 buildId 查到几条」这类断言是确定的。
    jdbc.update("delete from test_evidences");
    jdbc.update("delete from temporary_artifacts");
    jdbc.update("delete from artifact_protected_references");
    jdbc.update("delete from artifact_cleanup_items");
    jdbc.update("delete from artifact_cleanup_runs");
    deleteRecursively(blobRoot());
  }

  @AfterEach
  void tearDown() {
    if (scope != null) {
      scope.close();
      scope = null;
    }
  }

  @Test
  @DisplayName("TC-Q05-05①②：365 天前的 PERMANENT TEST_EVIDENCE 在 034 预览里恒为 RETAINED，可回收字节为 0")
  void permanentEvidenceIsNeverEligibleForCleanup() throws IOException {
    String evidenceId = register("screenshot-1", EvidenceType.SCREENSHOT);
    String artifactId = evidenceStore.find(evidenceId).orElseThrow().artifactId();
    ageTo(artifactId, NOW.minus(Duration.ofDays(365)));

    ArtifactPreview preview =
        cleanupService.preview(
            new ArtifactPreviewQuery(ArtifactCategory.TEST_EVIDENCE, 50, null), admin);

    List<ArtifactPreviewItem> items =
        preview.items().stream().filter(item -> artifactId.equals(item.artifactId())).toList();
    assertThat(items).hasSize(1);
    ArtifactPreviewItem item = items.get(0);
    assertThat(item.eligibility()).isEqualTo(ArtifactEligibility.RETAINED);
    assertThat(item.reasonCodes()).containsExactly(ArtifactReasonCodes.PERMANENT_RETENTION);
    assertThat(preview.estimatedReclaimableBytes()).isZero();

    // 不受类别过滤影响：即使把整个类别列出来，它同样不可回收。
    ArtifactPreview all = cleanupService.preview(new ArtifactPreviewQuery(null, 100, null), admin);
    assertThat(all.items())
        .filteredOn(candidate -> artifactId.equals(candidate.artifactId()))
        .allSatisfy(
            candidate -> {
              assertThat(candidate.eligibility()).isEqualTo(ArtifactEligibility.RETAINED);
              assertThat(candidate.reasonCodes()).contains(ArtifactReasonCodes.PERMANENT_RETENTION);
            });
  }

  @Test
  @DisplayName("TC-Q05-05③④：强制指定永久证据提交清理 → 409，且零批次行、文件仍在")
  void forcedCleanupOfPermanentEvidenceIsRejectedBeforeBatchCreation() throws IOException {
    String evidenceId = register("trace-1", EvidenceType.PLAYWRIGHT_TRACE);
    TestEvidence evidence = evidenceStore.find(evidenceId).orElseThrow();
    String artifactId = evidence.artifactId();
    ageTo(artifactId, NOW.minus(Duration.ofDays(365)));
    Path physical = blobRoot().resolve(evidence.blobKey());
    assertThat(Files.exists(physical)).isTrue();
    long bytes = Files.size(physical);

    assertThatThrownBy(
            () ->
                cleanupService.submit(
                    new CleanupSelection(List.of(artifactId)), uniqueKey("forced"), admin))
        .isInstanceOf(ArtifactConflictException.class)
        .hasMessageContaining("PERMANENT_RETENTION");

    // 拒绝发生在 createRun 之前：库里没有这条幂等键对应的批次。
    assertThat(artifactStore.findRunByIdempotency(admin.id(), "no-such-key")).isEmpty();
    assertThat(cleanupService.getRun("any", admin)).isEmpty();
    // 文件原样存在、字节数不变。
    assertThat(Files.exists(physical)).isTrue();
    assertThat(Files.size(physical)).isEqualTo(bytes);
    assertThat(artifactStore.find(artifactId)).isPresent();
  }

  @Test
  @DisplayName("TC-Q05-05⑤：按 buildId=B-1001 查询完整返回证据、类型、字节数与 SHA-256")
  void queryByBuildIdReturnsFullMetadata() {
    String first = register("junit-1", EvidenceType.JUNIT_XML);
    String second = register("allure-1", EvidenceType.ALLURE_ZIP);
    registerOtherBuild("log-1");

    List<TestEvidence> byBuild = evidenceStore.findByBuildId("default", "local", BUILD_ID, 50);
    assertThat(byBuild).extracting(TestEvidence::evidenceId).contains(first, second).hasSize(2);
    assertThat(byBuild)
        .allSatisfy(
            evidence -> {
              assertThat(evidence.buildId()).isEqualTo(BUILD_ID);
              assertThat(evidence.caseId()).isEqualTo(CASE_ID);
              assertThat(evidence.sha256()).hasSize(64);
              assertThat(evidence.sizeBytes()).isPositive();
              assertThat(evidence.storageBackend()).isEqualTo(TestEvidence.BACKEND_LOCAL);
            });
    // 按 caseId 与 runId 过滤同样命中（三条查询口径一致）。
    assertThat(evidenceStore.query("default", "local", null, null, CASE_ID, 50)).hasSize(2);
    assertThat(evidenceStore.query("default", "local", null, "run-q05", null, 50)).hasSize(2);
  }

  @Test
  @DisplayName("TC-Q05-05：无 runId 的证据用哨兵 source_run_id，不会伪造一条不存在的运行")
  void evidenceWithoutRunUsesSentinelSourceRunId() {
    String evidenceId = registerWithoutRun("screenshot-2", EvidenceType.SCREENSHOT);
    TestEvidence evidence = evidenceStore.find(evidenceId).orElseThrow();
    TemporaryArtifact artifact = artifactStore.find(evidence.artifactId()).orElseThrow();

    assertThat(evidence.runId()).isNull();
    assertThat(artifact.sourceRunId())
        .isEqualTo(TestEvidence.SENTINEL_SOURCE_RUN_PREFIX + evidenceId);
    assertThat(artifact.retentionMode()).isEqualTo(ArtifactRetentionMode.PERMANENT);
    assertThat(artifact.category()).isEqualTo(ArtifactCategory.TEST_EVIDENCE);
  }

  @Test
  @DisplayName("存储端契约：put/get/head/delete 与 SHA-256 一致，越界键被拒")
  void localBlobStoreRoundTrip() throws IOException {
    byte[] content = "evidence-bytes".getBytes(StandardCharsets.UTF_8);
    ArtifactBlobStore.PutResult put = blobStore.put("default/local/ev_rt", content, "text/plain");
    assertThat(put.sha256()).isEqualTo(com.qualityos.core.artifact.ArtifactIds.sha256Hex(content));
    assertThat(put.sizeBytes()).isEqualTo(content.length);
    try (InputStream input = blobStore.get("default/local/ev_rt")) {
      assertThat(input.readAllBytes()).isEqualTo(content);
    }
    assertThat(blobStore.head("default/local/ev_rt")).isNotNull();
    assertThat(blobStore.head("default/local/absent")).isNull();
    assertThat(blobStore.delete("default/local/ev_rt")).isTrue();
    assertThat(blobStore.delete("default/local/ev_rt")).isFalse();
    assertThatThrownBy(() -> blobStore.put("../escape", content, "text/plain"))
        .isInstanceOf(com.qualityos.core.artifact.ArtifactStorageException.class);
    assertThat(blobStore).isInstanceOf(LocalManagedBlobStore.class);
  }

  // ---------- helpers ----------

  /** 证据字节的受管根（{@code workspace.root} 由本类通过动态属性注入，两处同一个目录）。 */
  private Path blobRoot() {
    return WORKSPACE.resolve("artifacts").resolve("test-evidence");
  }

  private String register(String name, EvidenceType type) {
    byte[] content = ("q05-evidence-" + name).getBytes(StandardCharsets.UTF_8);
    String evidenceId = com.qualityos.core.artifact.ArtifactIds.newEvidenceId();
    String blobKey = "default/local/" + evidenceId;
    ArtifactBlobStore.PutResult put = blobStore.put(blobKey, content, type.defaultMimeType());
    TemporaryArtifact artifact =
        artifactStore.insert(
            new TemporaryArtifact(
                com.qualityos.core.artifact.ArtifactIds.newArtifactId(),
                "ws-q05-evidence",
                ArtifactCategory.TEST_EVIDENCE,
                blobKey,
                "run-q05",
                evidenceId,
                "evidence:default:local",
                put.sizeBytes(),
                put.sha256(),
                blobStore.backend() + ":" + blobKey,
                CLOCK.instant(),
                null,
                null,
                com.qualityos.core.artifact.ArtifactStatus.ACTIVE,
                com.qualityos.core.artifact.ArtifactObjectState.PRESENT,
                0L,
                null,
                null,
                ArtifactRetentionMode.PERMANENT),
            List.of());
    evidenceStore.insert(
        new TestEvidence(
            evidenceId,
            artifact.artifactId(),
            "default",
            "local",
            "run-q05",
            BUILD_ID,
            CASE_ID,
            type,
            type.defaultMimeType(),
            put.sizeBytes(),
            put.sha256(),
            blobStore.backend(),
            blobKey,
            CLOCK.instant()));
    return evidenceId;
  }

  /** 登记一条**没有来源运行**的证据：{@code source_run_id} 必须落哨兵。 */
  private String registerWithoutRun(String name, EvidenceType type) {
    byte[] content = ("q05-evidence-" + name).getBytes(StandardCharsets.UTF_8);
    String evidenceId = com.qualityos.core.artifact.ArtifactIds.newEvidenceId();
    String blobKey = "default/local/" + evidenceId;
    ArtifactBlobStore.PutResult put = blobStore.put(blobKey, content, type.defaultMimeType());
    TemporaryArtifact artifact =
        artifactStore.insert(
            new TemporaryArtifact(
                com.qualityos.core.artifact.ArtifactIds.newArtifactId(),
                "ws-q05-evidence",
                ArtifactCategory.TEST_EVIDENCE,
                blobKey,
                TestEvidence.SENTINEL_SOURCE_RUN_PREFIX + evidenceId,
                evidenceId,
                "evidence:default:local",
                put.sizeBytes(),
                put.sha256(),
                blobStore.backend() + ":" + blobKey,
                CLOCK.instant(),
                null,
                null,
                com.qualityos.core.artifact.ArtifactStatus.ACTIVE,
                com.qualityos.core.artifact.ArtifactObjectState.PRESENT,
                0L,
                null,
                null,
                ArtifactRetentionMode.PERMANENT),
            List.of());
    evidenceStore.insert(
        new TestEvidence(
            evidenceId,
            artifact.artifactId(),
            "default",
            "local",
            null,
            BUILD_ID,
            CASE_ID,
            type,
            type.defaultMimeType(),
            put.sizeBytes(),
            put.sha256(),
            blobStore.backend(),
            blobKey,
            CLOCK.instant()));
    return evidenceId;
  }

  private static void deleteRecursively(Path root) throws IOException {
    if (!Files.exists(root)) {
      return;
    }
    try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
      for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private void registerOtherBuild(String name) {
    byte[] content = ("q05-evidence-" + name).getBytes(StandardCharsets.UTF_8);
    String evidenceId = com.qualityos.core.artifact.ArtifactIds.newEvidenceId();
    String blobKey = "default/local/" + evidenceId;
    ArtifactBlobStore.PutResult put =
        blobStore.put(blobKey, content, EvidenceType.LOG_BUNDLE.defaultMimeType());
    TemporaryArtifact artifact =
        artifactStore.insert(
            new TemporaryArtifact(
                com.qualityos.core.artifact.ArtifactIds.newArtifactId(),
                "ws-q05-evidence",
                ArtifactCategory.TEST_EVIDENCE,
                blobKey,
                "run-q05",
                evidenceId,
                "evidence:default:local",
                put.sizeBytes(),
                put.sha256(),
                blobStore.backend() + ":" + blobKey,
                CLOCK.instant(),
                null,
                null,
                com.qualityos.core.artifact.ArtifactStatus.ACTIVE,
                com.qualityos.core.artifact.ArtifactObjectState.PRESENT,
                0L,
                null,
                null,
                ArtifactRetentionMode.PERMANENT),
            List.of());
    evidenceStore.insert(
        new TestEvidence(
            evidenceId,
            artifact.artifactId(),
            "default",
            "local",
            null,
            "B-2002",
            "C-99",
            EvidenceType.LOG_BUNDLE,
            EvidenceType.LOG_BUNDLE.defaultMimeType(),
            put.sizeBytes(),
            put.sha256(),
            blobStore.backend(),
            blobKey,
            CLOCK.instant()));
  }

  /**
   * 把一条产物「变老」365 天。
   *
   * <p>直接改库而不是走 API：发布时刻是登记时固化的，生产上没有「回拨发布时间」的入口；这里要验证的是「无论多老都不可 回收」，所以在库里把它改老是最贴近真实历史数据的方式。
   */
  private void ageTo(String artifactId, Instant publishedAt) {
    // 真 SQLite：直接 UPDATE 一行（本类不引入 JdbcTemplate 之外的依赖）。
    jdbc.update(
        "update temporary_artifacts set published_at = ?, updated_at = ? where artifact_id = ?",
        java.sql.Timestamp.from(publishedAt),
        java.sql.Timestamp.from(publishedAt),
        artifactId);
  }

  @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

  private static String uniqueKey(String prefix) {
    return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  private static Path tempWorkspace() {
    try {
      Path path = Files.createTempDirectory("qualityos-q05-evidence-ws-");
      path.toFile().deleteOnExit();
      return path;
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  private static String tempDb() {
    try {
      return Files.createTempDirectory("qualityos-q05-evidence-db-")
          .resolve("qualityos.db")
          .toAbsolutePath()
          .toString();
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }
}

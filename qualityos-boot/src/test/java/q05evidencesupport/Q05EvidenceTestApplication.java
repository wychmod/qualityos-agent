package q05evidencesupport;

import com.qualityos.core.artifact.ArtifactBlobStore;
import com.qualityos.core.artifact.ArtifactCleanupService;
import com.qualityos.core.artifact.ArtifactFileStore;
import com.qualityos.core.artifact.ArtifactRetentionPolicy;
import com.qualityos.core.artifact.ArtifactSourceRunLookup;
import com.qualityos.core.artifact.ArtifactStore;
import com.qualityos.core.artifact.DefaultArtifactCleanupServiceImpl;
import com.qualityos.core.artifact.TestEvidenceStore;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.storage.artifact.ArtifactCleanupItemRepository;
import com.qualityos.storage.artifact.ArtifactCleanupRunRepository;
import com.qualityos.storage.artifact.ArtifactProtectedReferenceRepository;
import com.qualityos.storage.artifact.JpaArtifactStore;
import com.qualityos.storage.artifact.JpaTestEvidenceStore;
import com.qualityos.storage.artifact.LocalManagedBlobStore;
import com.qualityos.storage.artifact.TemporaryArtifactRepository;
import com.qualityos.storage.artifact.TestEvidenceRepository;
import com.qualityos.tool.artifact.ManagedArtifactStorage;
import com.qualityos.tool.sandbox.Sandbox;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * PRD-Q05 证据归档测试引导类：真 SQLite（V1→V27）+ 真 034 清理服务 + 真受管文件。
 *
 * <p>刻意放在 {@code com.qualityos} 之外（同 Q04 的先例），避免被整机测试的 {@code scanBasePackages} 收编成重复的 JPA 定义；也刻意与
 * {@code q05support} 分包——同一包下的两个 {@code @SpringBootApplication} 会互相收编， 导致
 * {@code @EnableJpaRepositories} 被注册两遍（{@code BeanDefinitionOverrideException}）。
 *
 * <p>装配的每一件都是生产同一个类：{@link JpaArtifactStore} / {@link DefaultArtifactCleanupServiceImpl} / {@link
 * ManagedArtifactStorage} / {@link LocalManagedBlobStore}。唯一「放行」的是沙箱替身
 * （测试要写工作区临时目录，生产白名单为空即全拒），以及「来源运行一律已终态」的查询替身（测试不建真运行行）。
 */
@SpringBootApplication
@EnableJpaRepositories(basePackages = "com.qualityos.storage")
@EntityScan(basePackages = "com.qualityos.storage")
public class Q05EvidenceTestApplication {

  /** 放行全部文件动作的沙箱替身：只为让测试能写临时目录。 */
  @Bean
  public Sandbox q05PermissiveSandbox() {
    return action -> {};
  }

  /** 类别 TTL：永久类不参与，其余取契约默认。 */
  @Bean
  public ArtifactRetentionPolicy artifactRetentionPolicy(Clock clock) {
    Map<com.qualityos.core.artifact.ArtifactCategory, Duration> ttls =
        new EnumMap<>(com.qualityos.core.artifact.ArtifactCategory.class);
    ttls.put(com.qualityos.core.artifact.ArtifactCategory.TOOL_RESULT_CACHE, Duration.ofDays(7));
    ttls.put(com.qualityos.core.artifact.ArtifactCategory.TASK_SNAPSHOT, Duration.ofDays(30));
    ttls.put(com.qualityos.core.artifact.ArtifactCategory.PREFLIGHT_ARTIFACT, Duration.ofDays(7));
    // TEST_EVIDENCE 是永久类：即便有人误配 TTL，策略里的永久分支也会先返回 RETAINED。
    ttls.put(com.qualityos.core.artifact.ArtifactCategory.TEST_EVIDENCE, Duration.ofDays(7));
    return new ArtifactRetentionPolicy(ttls, clock);
  }

  /** 真受管文件端口（含 TEST_EVIDENCE 受管根）；根同样取 {@code workspace.root}。 */
  @Bean
  public ArtifactFileStore artifactFileStore(
      Sandbox q05PermissiveSandbox, @Value("${workspace.root:.qualityos}") String workspaceRoot) {
    Path root = Path.of(workspaceRoot).toAbsolutePath().normalize();
    return new ManagedArtifactStorage(
        root, root.resolve("file-change-snapshots"), q05PermissiveSandbox);
  }

  /** 真 034 产物存储。 */
  @Bean
  public ArtifactStore artifactStore(
      TemporaryArtifactRepository artifacts,
      ArtifactProtectedReferenceRepository references,
      ArtifactCleanupRunRepository runs,
      ArtifactCleanupItemRepository items,
      Clock clock) {
    return new JpaArtifactStore(
        artifacts, references, runs, items, null, "ws-q05-evidence", "rt-q05", clock);
  }

  /** 来源运行查询：测试不建真运行行，一律按「已终态」处理（否则 ACTIVE_SOURCE_RUN 会先挡住判定）。 */
  @Bean
  public ArtifactSourceRunLookup artifactSourceRunLookup() {
    return runId -> false;
  }

  /**
   * 全放行的授权器（测试直接调服务，不经 HTTP 身份）。
   *
   * <p>Bean 方法名与参数名一致不是巧合：{@code -parameters} 未开启时，同类型的多个候选按<b>参数名</b>无法区分， 这类装配错误只会在运行期暴露（{@code
   * NoUniqueBeanDefinitionException}）。
   */
  @Bean
  public com.qualityos.core.security.AccessAuthorizer q05AccessAuthorizer() {
    return new com.qualityos.core.security.DefaultAccessAuthorizer(true);
  }

  /**
   * 真 034 清理服务；执行器同步执行，便于断言。
   *
   * <p>按<b>接口</b>暴露：{@code ArtifactCleanupService} 是调用方唯一认识的类型，且避免与仓储 Bean 同名冲突。 需要实现类特有能力（{@code
   * reconcileOnStartup}）的用例可自行向下转型。
   */
  @Bean
  public ArtifactCleanupService artifactCleanupService(
      ArtifactStore artifactStore,
      ArtifactFileStore artifactFileStore,
      ArtifactRetentionPolicy policy,
      ArtifactSourceRunLookup runLookup,
      com.qualityos.core.security.AccessAuthorizer q05AccessAuthorizer,
      Clock clock) {
    Executor direct = Runnable::run;
    return new DefaultArtifactCleanupServiceImpl(
        artifactStore,
        artifactFileStore,
        policy,
        runLookup,
        q05AccessAuthorizer,
        direct,
        null,
        "rt-q05");
  }

  /** 证据写入端口（真 JPA）。 */
  @Bean
  public TestEvidenceStore testEvidenceStore(TestEvidenceRepository repository) {
    return new JpaTestEvidenceStore(repository);
  }

  /**
   * 本地受管证据存储（真实现）。
   *
   * <p>根必须取 {@code workspace.root}（用例通过动态属性注入同一个临时目录），不能读本类自己的静态目录： 两处不一致时，证据落在 A、用例去 B
   * 找，会误判为「文件没写」。
   */
  @Bean
  public ArtifactBlobStore artifactBlobStore(
      @Value("${workspace.root:.qualityos}") String workspaceRoot) {
    return new LocalManagedBlobStore(Path.of(workspaceRoot));
  }

  /** 固定时钟：发布时间与「365 天前」的计算必须稳定。 */
  @Bean
  public Clock q05EvidenceClock() {
    return Clock.fixed(java.time.Instant.parse("2026-12-29T10:00:00Z"), java.time.ZoneOffset.UTC);
  }

  /** 工作区根（与生产同前缀）。 */
  @Bean
  public String q05WorkspaceRootMarker(@Value("${workspace.root:.qualityos}") String root) {
    return root;
  }

  /** 项目作用域默认值（与生产同口径）。 */
  public static ProjectContext defaultScope() {
    return ProjectContext.ofOrDefault(null, null);
  }
}

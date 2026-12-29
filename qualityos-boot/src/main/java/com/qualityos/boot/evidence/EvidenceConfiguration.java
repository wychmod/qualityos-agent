package com.qualityos.boot.evidence;

import com.qualityos.core.artifact.ArtifactBlobStore;
import com.qualityos.core.artifact.EvidenceSummaryReader;
import com.qualityos.core.artifact.TestEvidenceStore;
import com.qualityos.storage.artifact.JpaTestEvidenceStore;
import com.qualityos.storage.artifact.LocalManagedBlobStore;
import com.qualityos.storage.artifact.S3CompatibleBlobStore;
import com.qualityos.storage.artifact.TestEvidenceRepository;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 测试证据存储的装配根（PRD-Q05 / FR-006）。
 *
 * <p>后端选择是<b>显式</b>的（{@code qualityos.evidence.storage-backend}），没有「S3 配了就用 S3、没配就悄悄回落本地」这种
 * 猜测逻辑：证据是审计物，落错地方比落不下来更难发现。选 {@code s3} 但凭证不全会让构造期校验直接失败。
 *
 * <p>一个实现同时充当 {@link TestEvidenceStore} 与 {@link EvidenceSummaryReader}：两者读的是同一张表， 合并后回调载荷里的 {@code
 * evidenceSummary} 与查询接口返回的证据必然一致。
 */
@Configuration
@EnableConfigurationProperties(EvidenceProperties.class)
public class EvidenceConfiguration {

  private static final Logger LOG = LoggerFactory.getLogger(EvidenceConfiguration.class);

  /**
   * 证据落盘目录。
   *
   * <p>刻意与 034 的 {@code TEST_EVIDENCE} 受管根完全一致（{@code <workspace>/artifacts/test-evidence}）： 登记行指向
   * {@code artifacts/test-evidence/<key>}，而 {@code ManagedArtifactStorage} 按 {@link
   * com.qualityos.core.artifact.ArtifactCategory#TEST_EVIDENCE}{@code .managedRelativeRoot()}
   * 解析同一路径。 两处不一致时，证据登记成功但 034 的读取 / 删除路径找不到文件。
   */
  /**
   * 对外暴露的字节存储端（全容器唯一的 {@link ArtifactBlobStore}）。
   *
   * <p><b>两个实现都不单独暴露成 Bean</b>：{@link LocalManagedBlobStore} 与 {@link S3CompatibleBlobStore} 都实现
   * {@link ArtifactBlobStore}，各自注册会让按类型注入看到多个候选而直接启动失败 （{@code
   * NoUniqueBeanDefinitionException}）。这里在同一个工厂方法里构造、按配置返回其中一个。
   *
   * <p>本地后端的根与 034 的 {@code TEST_EVIDENCE} 受管根完全一致（{@code <workspace>/artifacts/test-evidence}）：
   * 登记行指向该目录，{@code ManagedArtifactStorage} 也按 {@link
   * com.qualityos.core.artifact.ArtifactCategory#TEST_EVIDENCE}{@code .managedRelativeRoot()}
   * 解析同一路径。 两处不一致时会出现「证据登记成功、034 的读取 / 删除路径找不到文件」。
   *
   * <p>选 {@code s3} 但四项凭证缺任何一项时<b>启动失败</b>：让运维在部署时就看到问题，而不是等第一条证据上传才 500。
   */
  @Bean
  public ArtifactBlobStore artifactBlobStore(
      EvidenceProperties properties,
      @Value("${workspace.root:.qualityos}") String workspaceRoot,
      Clock clock) {
    if (!properties.usesS3()) {
      return new LocalManagedBlobStore(Path.of(workspaceRoot));
    }
    EvidenceProperties.S3 s3 = properties.s3();
    S3CompatibleBlobStore store =
        new S3CompatibleBlobStore(
            s3.endpoint(), s3.region(), s3.bucket(), s3.accessKey(), s3.secretKey(), clock);
    if (!store.configured()) {
      throw new IllegalStateException(
          "qualityos.evidence.storage-backend=s3 但 endpoint / bucket / access-key / secret-key 未配齐");
    }
    // 配置值同样是可注入的输入：日志前就地净化换行（findsecbugs 只认字面量形态）。
    LOG.info(
        "测试证据改用 S3 兼容存储：region={} bucket={}",
        s3.region().replaceAll("[\r\n]", "_"),
        s3.bucket().replaceAll("[\r\n]", "_"));
    return store;
  }

  /**
   * 预签名下载链接的有效期（本地后端不用它）。
   *
   * <p>用 web 模块自己的 {@code PresignTtl} 而不是 boot 的配置记录：web 只依赖 core / storage， 反向 import boot 会让「web
   * 单独测试」不再成立。
   */
  @Bean
  public com.qualityos.web.api.dto.PresignTtl evidencePresignTtl(EvidenceProperties properties) {
    return new com.qualityos.web.api.dto.PresignTtl(
        Duration.ofSeconds(properties.s3().presignTtlSeconds()));
  }

  /**
   * 证据存储（唯一实例）。
   *
   * <p><b>只注册这一个 Bean</b>：实现类同时是 {@link TestEvidenceStore} 与 {@link EvidenceSummaryReader}，
   * 按类型注入时两种接口都能找到它；再额外暴露「接口别名的 Bean」会让 {@code ObjectProvider<EvidenceSummaryReader>}
   * 看到两个候选而直接启动失败（{@code NoUniqueBeanDefinitionException}）。
   */
  @Bean
  public JpaTestEvidenceStore testEvidenceStore(TestEvidenceRepository repository) {
    return new JpaTestEvidenceStore(repository);
  }
}

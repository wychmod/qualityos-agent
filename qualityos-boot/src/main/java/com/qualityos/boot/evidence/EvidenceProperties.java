package com.qualityos.boot.evidence;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 测试证据存储配置（{@code qualityos.evidence.*}，契约 §5）。
 *
 * <p>{@code storage-backend} 只有两个合法值：{@code local}（默认）与 {@code s3}。写成枚举以外的东西一律启动失败—— 静默回落 local
 * 会让「配了 S3 却一直在写本地盘」变成只有翻文件系统才能发现的事故。
 *
 * <p>{@code access-key} / {@code secret-key} 会注册进 {@link
 * com.qualityos.core.security.SensitiveDataSanitizer}， 因此任何失败摘要、诊断报告与日志都不会带出它们。本记录的 {@link
 * #toString()} 也不回显。
 *
 * @param storageBackend 存储后端（{@code local} / {@code s3}）
 * @param s3 S3 兼容端点参数
 */
@ConfigurationProperties(prefix = "qualityos.evidence")
public record EvidenceProperties(
    @DefaultValue("local") String storageBackend, @DefaultValue S3 s3) {

  public EvidenceProperties {
    storageBackend = normalizeBackend(storageBackend);
    s3 = s3 == null ? S3.defaults() : s3;
  }

  /** 是否使用 S3 后端。 */
  public boolean usesS3() {
    return BACKEND_S3.equals(storageBackend);
  }

  /** 合法的 S3 后端名。 */
  public static final String BACKEND_S3 = "s3";

  /** 合法的本地后端名。 */
  public static final String BACKEND_LOCAL = "local";

  /** 归一化：空白取默认；未知值启动失败（不静默回落）。 */
  public static String normalizeBackend(String value) {
    if (value == null || value.isBlank()) {
      return BACKEND_LOCAL;
    }
    String trimmed = value.trim();
    if (BACKEND_LOCAL.equals(trimmed) || BACKEND_S3.equals(trimmed)) {
      return trimmed;
    }
    throw new IllegalArgumentException(
        "qualityos.evidence.storage-backend 只能是 local 或 s3，收到: " + trimmed);
  }

  /** 不回显密钥。 */
  @Override
  public String toString() {
    // 不回显密钥：诊断报告可能整体序列化配置对象。
    return "EvidenceProperties[storageBackend=" + storageBackend + ", s3=" + s3 + "]";
  }

  /**
   * S3 兼容存储参数。
   *
   * @param endpoint 端点（如 {@code https://minio.local:9000}）
   * @param region 区域
   * @param bucket 桶名
   * @param accessKey 访问键
   * @param secretKey 密钥
   * @param presignTtlSeconds 预签名下载链接有效期（秒）
   */
  public record S3(
      @DefaultValue("") String endpoint,
      @DefaultValue("us-east-1") String region,
      @DefaultValue("") String bucket,
      @DefaultValue("") String accessKey,
      @DefaultValue("") String secretKey,
      @DefaultValue("900") long presignTtlSeconds) {

    public S3 {
      if (presignTtlSeconds <= 0) {
        throw new IllegalArgumentException("qualityos.evidence.s3.presign-ttl-seconds 必须大于 0");
      }
    }

    static S3 defaults() {
      return new S3("", "us-east-1", "", "", "", 900);
    }

    /** 四个必填项是否齐全。 */
    public boolean configured() {
      return endpoint != null
          && !endpoint.isBlank()
          && bucket != null
          && !bucket.isBlank()
          && accessKey != null
          && !accessKey.isBlank()
          && secretKey != null
          && !secretKey.isBlank();
    }

    /**
     * 诊断串：三个非敏感字段就地净化换行（配置值同样是可注入的输入），凭证只报「已/未配置」。
     *
     * <p>findsecbugs 只认「表达式里直接写 {@code replaceAll("[\r\n]", "_")} 字面量」的形态。
     */
    @Override
    public String toString() {
      return "S3[endpoint="
          + endpoint.replaceAll("[\r\n]", "_")
          + ", region="
          + region.replaceAll("[\r\n]", "_")
          + ", bucket="
          + bucket.replaceAll("[\r\n]", "_")
          + ", credentials="
          + (configured() ? "<redacted>" : "<unset>")
          + "]";
    }
  }
}

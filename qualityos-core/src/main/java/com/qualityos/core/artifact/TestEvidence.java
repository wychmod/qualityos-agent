package com.qualityos.core.artifact;

import java.time.Instant;

/**
 * 一条永久测试证据（PRD-Q05 / 数据模型 §1 {@code test_evidences}）。
 *
 * <p>与 {@link TemporaryArtifact} 的分工：那个记录「受管文件在哪、过期没、能不能删」，本记录回答「这条证据是哪次构建、 哪个用例、什么类型、校验和是多少」。两者用
 * {@code artifact_id} 一对一绑定（表上有 UNIQUE），因此证据永远可以回落到 034 的受管文件与保护引用体系，而不必再造一套存储。
 *
 * <p>{@code runId} 可为空（不是所有证据都来自一次 Agent 运行，例如外部 CI 直接上传的 Allure 包）。此时 {@code
 * temporary_artifacts.source_run_id} 写哨兵 {@code "evidence:" + evidenceId}——那一列是 NOT NULL，
 * 用哨兵而不是空串，是为了让「这行不归属于任何运行」在数据上一眼可辨。
 *
 * @param evidenceId 证据标识（{@code ev_} + 20 位 hex）
 * @param artifactId 绑定的 034 产物标识
 * @param projectId 作用域项目
 * @param env 作用域环境
 * @param runId 来源运行；可为 {@code null}
 * @param buildId 构建号（如 {@code B-1001}）
 * @param caseId 用例号（如 {@code C-42}）
 * @param evidenceType 证据类型
 * @param mimeType 内容类型
 * @param sizeBytes 字节数
 * @param sha256 内容 SHA-256
 * @param storageBackend 存储后端（{@code local} / {@code s3}）
 * @param blobKey 后端内的定位键
 * @param createdAt 登记时刻
 */
public record TestEvidence(
    String evidenceId,
    String artifactId,
    String projectId,
    String env,
    String runId,
    String buildId,
    String caseId,
    EvidenceType evidenceType,
    String mimeType,
    long sizeBytes,
    String sha256,
    String storageBackend,
    String blobKey,
    Instant createdAt) {

  /** 未指定运行时的 {@code source_run_id} 前缀。 */
  public static final String SENTINEL_SOURCE_RUN_PREFIX = "evidence:";

  /** 本地受管存储的后端名。 */
  public static final String BACKEND_LOCAL = "local";

  /** S3 兼容存储的后端名。 */
  public static final String BACKEND_S3 = "s3";

  public TestEvidence {
    if (evidenceId == null || evidenceId.isBlank()) {
      throw new IllegalArgumentException("evidenceId 不能为空");
    }
    if (artifactId == null || artifactId.isBlank()) {
      throw new IllegalArgumentException("artifactId 不能为空");
    }
    if (evidenceType == null) {
      throw new IllegalArgumentException("evidenceType 不能为空");
    }
    if (storageBackend == null || storageBackend.isBlank()) {
      throw new IllegalArgumentException("storageBackend 不能为空");
    }
    if (blobKey == null || blobKey.isBlank()) {
      throw new IllegalArgumentException("blobKey 不能为空");
    }
  }

  /** 034 登记行应写的 {@code source_run_id}：给了运行就用运行，否则用哨兵。 */
  public String sourceRunIdForArtifact() {
    return (runId == null || runId.isBlank()) ? SENTINEL_SOURCE_RUN_PREFIX + evidenceId : runId;
  }
}

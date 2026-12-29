package com.qualityos.storage.artifact;

import com.qualityos.core.artifact.EvidenceType;
import com.qualityos.core.artifact.TestEvidence;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * {@code test_evidences} 表的 JPA 映射（PRD-Q05，Flyway V27）。
 *
 * <p>与 {@code temporary_artifacts} 一对一绑定（{@code artifact_id} UNIQUE）：证据记录只回答「哪次构建 / 哪个用例 / 什么类型 /
 * 校验和」，文件在哪、能不能删仍归 034 管。这样「永久保护」不需要在两张表上各实现一遍。
 */
@Entity
@Table(name = "test_evidences")
public class TestEvidenceEntity {

  @Id
  @Column(name = "evidence_id", nullable = false, length = 64)
  private String evidenceId;

  @Column(name = "artifact_id", nullable = false, unique = true, length = 64)
  private String artifactId;

  @Column(name = "project_id", nullable = false, length = 64)
  private String projectId;

  @Column(name = "env", nullable = false, length = 64)
  private String env;

  @Column(name = "run_id", length = 64)
  private String runId;

  @Column(name = "build_id", length = 128)
  private String buildId;

  @Column(name = "case_id", length = 128)
  private String caseId;

  @Column(name = "evidence_type", nullable = false, length = 32)
  private String evidenceType;

  @Column(name = "mime_type", nullable = false, length = 128)
  private String mimeType;

  @Column(name = "size_bytes", nullable = false)
  private long sizeBytes;

  @Column(name = "sha256", nullable = false, length = 64)
  private String sha256;

  @Column(name = "storage_backend", nullable = false, length = 32)
  private String storageBackend;

  @Column(name = "blob_key", nullable = false)
  private String blobKey;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  /** JPA 要求的无参构造。 */
  protected TestEvidenceEntity() {}

  public static TestEvidenceEntity from(TestEvidence evidence) {
    TestEvidenceEntity entity = new TestEvidenceEntity();
    entity.evidenceId = evidence.evidenceId();
    entity.artifactId = evidence.artifactId();
    entity.projectId = evidence.projectId();
    entity.env = evidence.env();
    entity.runId = evidence.runId();
    entity.buildId = evidence.buildId();
    entity.caseId = evidence.caseId();
    entity.evidenceType = evidence.evidenceType().name();
    entity.mimeType = evidence.mimeType();
    entity.sizeBytes = evidence.sizeBytes();
    entity.sha256 = evidence.sha256();
    entity.storageBackend = evidence.storageBackend();
    entity.blobKey = evidence.blobKey();
    entity.createdAt = evidence.createdAt();
    return entity;
  }

  public TestEvidence toDomain() {
    return new TestEvidence(
        evidenceId,
        artifactId,
        projectId,
        env,
        runId,
        buildId,
        caseId,
        EvidenceType.valueOf(evidenceType),
        mimeType,
        sizeBytes,
        sha256,
        storageBackend,
        blobKey,
        createdAt);
  }

  public String getEvidenceId() {
    return evidenceId;
  }

  public String getArtifactId() {
    return artifactId;
  }

  public String getProjectId() {
    return projectId;
  }

  public String getEnv() {
    return env;
  }

  public String getRunId() {
    return runId;
  }

  public String getBuildId() {
    return buildId;
  }

  public String getCaseId() {
    return caseId;
  }

  public String getEvidenceType() {
    return evidenceType;
  }

  public String getMimeType() {
    return mimeType;
  }

  public long getSizeBytes() {
    return sizeBytes;
  }

  public String getSha256() {
    return sha256;
  }

  public String getStorageBackend() {
    return storageBackend;
  }

  public String getBlobKey() {
    return blobKey;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}

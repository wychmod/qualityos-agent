package com.qualityos.web.api.dto;

import com.qualityos.core.artifact.TestEvidence;

/**
 * 测试证据的对外视图（契约 §4）。
 *
 * <p>{@code downloadUrl} 只在后端支持预签名（S3）时给出；本地后端为 {@code null}，客户端改走 {@code GET
 * /api/v1/evidences/{evidenceId}/content}。绝不在列表里内联字节——一次 Allure 包可能就是几十兆。
 *
 * @param evidenceId 证据标识
 * @param artifactId 绑定的 034 产物标识
 * @param runId 来源运行（可为 null）
 * @param buildId 构建号（可为 null）
 * @param caseId 用例号（可为 null）
 * @param evidenceType 证据类型
 * @param mimeType 内容类型
 * @param sizeBytes 字节数
 * @param sha256 内容摘要
 * @param storageBackend 存储后端
 * @param downloadUrl 预签名下载链接（本地后端为 null）
 * @param createdAt 登记时刻
 * @param projectId 作用域项目
 * @param env 作用域环境
 */
public record TestEvidenceView(
    String evidenceId,
    String artifactId,
    String runId,
    String buildId,
    String caseId,
    String evidenceType,
    String mimeType,
    long sizeBytes,
    String sha256,
    String storageBackend,
    String downloadUrl,
    String createdAt,
    String projectId,
    String env) {

  /** 从领域记录投影（{@code downloadUrl} 由调用方按后端能力补齐）。 */
  public static TestEvidenceView from(TestEvidence evidence, String downloadUrl) {
    return new TestEvidenceView(
        evidence.evidenceId(),
        evidence.artifactId(),
        evidence.runId(),
        evidence.buildId(),
        evidence.caseId(),
        evidence.evidenceType().name(),
        evidence.mimeType(),
        evidence.sizeBytes(),
        evidence.sha256(),
        evidence.storageBackend(),
        downloadUrl,
        evidence.createdAt() == null ? null : evidence.createdAt().toString(),
        evidence.projectId(),
        evidence.env());
  }
}

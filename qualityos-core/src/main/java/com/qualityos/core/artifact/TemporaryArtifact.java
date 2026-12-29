package com.qualityos.core.artifact;

import java.time.Instant;

/**
 * 已登记的产物（数据模型 §2.1）。
 *
 * <p>PRD-Q05 追加 {@code retentionMode}：{@link ArtifactRetentionMode#PERMANENT} 的行既不会被 034 预览标成
 * {@code ELIGIBLE}，也不会被任何清理批次删除。18 参构造保留为兼容重载（按 {@link ArtifactRetentionMode#TEMPORARY} 处理）， 因此 034
 * 既有调用点与测试夹具零改动。
 *
 * @param artifactId 服务端分配、不可复用的 ID
 * @param workspaceKey 工作区标识（HTTP 请求不提供）
 * @param category 类别
 * @param storageKey 类别受管根内的相对存储键
 * @param sourceRunId 来源运行
 * @param sourceObjectId 来源对象
 * @param sourceSessionId 来源会话（可为 null）
 * @param sizeBytes 发布时核实的逻辑字节数
 * @param contentSha256 发布时的 SHA-256
 * @param storageFingerprint 内部根 + 物理对象身份
 * @param publishedAt 发布时刻
 * @param retainUntil 单件延长到的时刻（可为 null）
 * @param retentionReason 延长原因码（可为 null）
 * @param status 治理状态
 * @param objectState 物理对象确认结果
 * @param version 递增版本，竞争写入的复核条件
 * @param deletedAt 确认缺失时刻（可为 null）
 * @param lastFailureCode 最近失败原因码（可为 null）
 * @param retentionMode 保留模式（PRD-Q05；缺省 {@link ArtifactRetentionMode#TEMPORARY}）
 */
public record TemporaryArtifact(
    String artifactId,
    String workspaceKey,
    ArtifactCategory category,
    String storageKey,
    String sourceRunId,
    String sourceObjectId,
    String sourceSessionId,
    long sizeBytes,
    String contentSha256,
    String storageFingerprint,
    Instant publishedAt,
    Instant retainUntil,
    String retentionReason,
    ArtifactStatus status,
    ArtifactObjectState objectState,
    long version,
    Instant deletedAt,
    String lastFailureCode,
    ArtifactRetentionMode retentionMode) {

  /** 034 既有 18 参构造兼容：按临时保留模式处理。 */
  public TemporaryArtifact(
      String artifactId,
      String workspaceKey,
      ArtifactCategory category,
      String storageKey,
      String sourceRunId,
      String sourceObjectId,
      String sourceSessionId,
      long sizeBytes,
      String contentSha256,
      String storageFingerprint,
      Instant publishedAt,
      Instant retainUntil,
      String retentionReason,
      ArtifactStatus status,
      ArtifactObjectState objectState,
      long version,
      Instant deletedAt,
      String lastFailureCode) {
    this(
        artifactId,
        workspaceKey,
        category,
        storageKey,
        sourceRunId,
        sourceObjectId,
        sourceSessionId,
        sizeBytes,
        contentSha256,
        storageFingerprint,
        publishedAt,
        retainUntil,
        retentionReason,
        status,
        objectState,
        version,
        deletedAt,
        lastFailureCode,
        ArtifactRetentionMode.TEMPORARY);
  }

  public TemporaryArtifact {
    retentionMode = retentionMode == null ? ArtifactRetentionMode.TEMPORARY : retentionMode;
  }

  /** 是否永久保留（清理一律跳过）。 */
  public boolean permanent() {
    return retentionMode == ArtifactRetentionMode.PERMANENT;
  }

  /** 读取端可用性：登记状态 + 物理确认结果。 */
  public ArtifactAvailability availability() {
    if (status == null) {
      return ArtifactAvailability.UNAVAILABLE;
    }
    return switch (status) {
      case ACTIVE ->
          objectState == ArtifactObjectState.ABSENT
              ? ArtifactAvailability.EXPIRED
              : ArtifactAvailability.AVAILABLE;
      case CLAIMING_DELETE -> ArtifactAvailability.CLEANUP_IN_PROGRESS;
      case DELETED -> ArtifactAvailability.EXPIRED;
      case FAILED ->
          objectState == ArtifactObjectState.PRESENT
              ? ArtifactAvailability.AVAILABLE
              : ArtifactAvailability.UNAVAILABLE;
    };
  }
}

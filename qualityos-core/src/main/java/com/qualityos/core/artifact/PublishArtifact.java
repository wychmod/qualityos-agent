package com.qualityos.core.artifact;

import java.time.Instant;

/**
 * 登记请求（契约 §1）。生产端已把不可变派生文件发布到受管路径，本记录只描述来源与保留诉求。
 *
 * <p>PRD-Q05 追加 {@code retentionMode}：测试证据以 {@link ArtifactRetentionMode#PERMANENT} 登记， 034
 * 的清理从此永不触及它。6 参构造保留为兼容重载（按临时处理），既有生产端与夹具零改动。
 *
 * @param category 产物类别
 * @param storageKey 由生产端在类别受管根内分配的相对存储键
 * @param sourceRunId 018 运行 ID（必填；未知运行按受保护处理）
 * @param sourceObjectId 类别对应的来源对象 ID（引用 / 变更 / 附件）
 * @param sourceSessionId 来源会话（可得时填）
 * @param retainUntil 单件延长到的时刻（可为 null；不影响类别 TTL 起算）
 * @param retentionMode 保留模式；{@code null} 按 {@link ArtifactRetentionMode#TEMPORARY}
 */
public record PublishArtifact(
    ArtifactCategory category,
    String storageKey,
    String sourceRunId,
    String sourceObjectId,
    String sourceSessionId,
    Instant retainUntil,
    ArtifactRetentionMode retentionMode) {

  /** 034 既有 6 参构造兼容：临时保留。 */
  public PublishArtifact(
      ArtifactCategory category,
      String storageKey,
      String sourceRunId,
      String sourceObjectId,
      String sourceSessionId,
      Instant retainUntil) {
    this(
        category,
        storageKey,
        sourceRunId,
        sourceObjectId,
        sourceSessionId,
        retainUntil,
        ArtifactRetentionMode.TEMPORARY);
  }

  public PublishArtifact {
    retentionMode = retentionMode == null ? ArtifactRetentionMode.TEMPORARY : retentionMode;
  }

  /** 永久保留的测试证据登记请求。 */
  public static PublishArtifact permanentEvidence(
      ArtifactCategory category,
      String storageKey,
      String sourceRunId,
      String sourceObjectId,
      String sourceSessionId) {
    return new PublishArtifact(
        category,
        storageKey,
        sourceRunId,
        sourceObjectId,
        sourceSessionId,
        null,
        ArtifactRetentionMode.PERMANENT);
  }
}

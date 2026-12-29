package com.qualityos.core.media;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import java.time.Instant;

/**
 * 受管媒体附件的轻量元数据（PRD-Q04 FR-003）：一行 {@code media_attachments}，<b>不含</b>字节内容。
 *
 * <p>二进制落在工作区 {@code <workspace>/media/<projectId>/<env>/} 下的受管子目录，只经 {@link MediaStore} 按 {@code
 * mediaId} 流式读取；本记录会随 {@code ToolResult} / 会话消息一起序列化，因此必须保持轻量（FR-004）。
 *
 * @param mediaId 受管附件标识（{@code ^med_[0-9a-f]{16,32}$}）
 * @param projectId 所属业务项目（PRD-Q02 隔离维度）
 * @param env 所属目标环境（PRD-Q02 隔离维度）
 * @param sessionId 归属会话（可空：未绑定会话的上传）
 * @param runId 归属运行（可空：非运行期上传 / 工具截图）
 * @param ownerPrincipalId 上传者主体（可空：无认证本地模式）
 * @param mimeType 白名单 MIME（{@code image/png} / {@code image/jpeg} / {@code image/webp}）
 * @param sizeBytes 原始字节数
 * @param sha256 原始字节的 SHA-256（64 位小写十六进制）
 * @param storageKey 工作区内的相对存储键（相对媒体根，分隔符统一 {@code /}）
 * @param detailLevel 上传时指定的精细化档位（{@code low | auto | high}，缺省 {@code auto}）
 * @param altText 上传时提供的替代文本（空串表示未提供）
 * @param createdAt 登记时间
 */
public record MediaAttachment(
    String mediaId,
    String projectId,
    String env,
    String sessionId,
    String runId,
    String ownerPrincipalId,
    String mimeType,
    long sizeBytes,
    String sha256,
    String storageKey,
    String detailLevel,
    String altText,
    @JsonSerialize(using = InstantJson.Serializer.class)
        @JsonDeserialize(using = InstantJson.Deserializer.class)
        Instant createdAt) {

  public MediaAttachment {
    mediaId = mediaId == null ? "" : mediaId.trim();
    projectId = projectId == null ? "" : projectId.trim();
    env = env == null ? "" : env.trim();
    mimeType = mimeType == null ? "" : mimeType.trim();
    sha256 = sha256 == null ? "" : sha256.trim();
    storageKey = storageKey == null ? "" : storageKey.trim();
    detailLevel = ImagePart.normalizeDetail(detailLevel);
    altText = altText == null ? "" : altText;
    createdAt = createdAt == null ? Instant.EPOCH : createdAt;
  }

  /** 兼容构造：未持久化精细化 / 替代文本时按默认值补齐。 */
  public MediaAttachment(
      String mediaId,
      String projectId,
      String env,
      String sessionId,
      String runId,
      String ownerPrincipalId,
      String mimeType,
      long sizeBytes,
      String sha256,
      String storageKey,
      Instant createdAt) {
    this(
        mediaId,
        projectId,
        env,
        sessionId,
        runId,
        ownerPrincipalId,
        mimeType,
        sizeBytes,
        sha256,
        storageKey,
        ImagePart.DETAIL_AUTO,
        "",
        createdAt);
  }

  /** 归一为消息侧的图片引用（使用持久化的 detailLevel / altText）。 */
  public ImagePart toImagePart() {
    return new ImagePart(mediaId, mimeType, detailLevel, altText, sizeBytes, sha256);
  }

  /** 归一为消息侧的图片引用（显式覆盖 detailLevel / altText）。 */
  public ImagePart toImagePart(String detailLevel, String altText) {
    return new ImagePart(mediaId, mimeType, detailLevel, altText, sizeBytes, sha256);
  }
}

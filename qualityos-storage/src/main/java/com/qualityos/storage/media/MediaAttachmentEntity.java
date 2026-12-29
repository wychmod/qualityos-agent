package com.qualityos.storage.media;

import com.qualityos.core.media.MediaAttachment;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/**
 * {@code media_attachments} 表的 JPA 映射（PRD-Q04，Flyway V26）。
 *
 * <p>表结构唯一权威是双轨 Flyway 脚本，本类只做映射（禁用 {@code ddl-auto} 改结构）。主键 {@code mediaId} 由调用方生成， {@link
 * #insertAsNew()} 显式声明新增语义——重复主键必须抛错，绝不退化成覆盖写（否则同一标识会悄悄换掉别人的图）。
 *
 * <p>本表只存元数据：<b>没有</b>字节或 Base64 列（FR-004 / SC-002）。
 */
@Entity
@Table(name = "media_attachments")
public class MediaAttachmentEntity implements Persistable<String> {

  @Transient private boolean insertPending;

  @Id
  @Column(name = "media_id", nullable = false, length = 64)
  private String mediaId;

  @Column(name = "project_id", nullable = false, length = 64)
  private String projectId;

  @Column(name = "env", nullable = false, length = 64)
  private String env;

  @Column(name = "session_id", length = 255)
  private String sessionId;

  @Column(name = "run_id", length = 128)
  private String runId;

  @Column(name = "owner_principal_id", length = 128)
  private String ownerPrincipalId;

  @Column(name = "mime_type", nullable = false, length = 64)
  private String mimeType;

  @Column(name = "size_bytes", nullable = false)
  private long sizeBytes;

  @Column(name = "sha256", nullable = false, length = 64)
  private String sha256;

  @Column(name = "storage_key", nullable = false, length = 512)
  private String storageKey;

  @Column(name = "detail_level", nullable = false, length = 16)
  private String detailLevel;

  @Column(name = "alt_text", nullable = false, length = 512)
  private String altText;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  /** JPA 要求的无参构造。 */
  protected MediaAttachmentEntity() {}

  /** 从领域记录构造新行。 */
  public static MediaAttachmentEntity from(MediaAttachment attachment) {
    MediaAttachmentEntity entity = new MediaAttachmentEntity();
    entity.mediaId = attachment.mediaId();
    entity.projectId = attachment.projectId();
    entity.env = attachment.env();
    entity.sessionId = attachment.sessionId();
    entity.runId = attachment.runId();
    entity.ownerPrincipalId = attachment.ownerPrincipalId();
    entity.mimeType = attachment.mimeType();
    entity.sizeBytes = attachment.sizeBytes();
    entity.sha256 = attachment.sha256();
    entity.storageKey = attachment.storageKey();
    entity.detailLevel = attachment.detailLevel();
    entity.altText = attachment.altText();
    entity.createdAt = attachment.createdAt();
    return entity;
  }

  /** 声明为新增：主键已给定，仍必须走 INSERT。 */
  public void insertAsNew() {
    this.insertPending = true;
  }

  @Override
  public String getId() {
    return mediaId;
  }

  @Override
  public boolean isNew() {
    return insertPending;
  }

  @PostPersist
  @PostLoad
  void clearInsertPending() {
    this.insertPending = false;
  }

  /** 转回领域记录（轻量元数据）。 */
  public MediaAttachment toDomain() {
    return new MediaAttachment(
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
        detailLevel,
        altText,
        createdAt);
  }

  public String getMediaId() {
    return mediaId;
  }

  public String getProjectId() {
    return projectId;
  }

  public String getEnv() {
    return env;
  }

  public String getSessionId() {
    return sessionId;
  }

  public String getRunId() {
    return runId;
  }

  public String getOwnerPrincipalId() {
    return ownerPrincipalId;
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

  public String getStorageKey() {
    return storageKey;
  }

  public String getDetailLevel() {
    return detailLevel;
  }

  public String getAltText() {
    return altText;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}

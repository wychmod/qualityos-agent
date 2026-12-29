package com.qualityos.storage.media;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** {@code media_attachments} 仓储（PRD-Q04）。 */
public interface MediaAttachmentRepository extends JpaRepository<MediaAttachmentEntity, String> {

  /** 按作用域查一条：跨项目 / 跨环境的同名标识一律查不到（防越权窃图）。 */
  Optional<MediaAttachmentEntity> findByMediaIdAndProjectIdAndEnv(
      String mediaId, String projectId, String env);

  /** 按会话查（供诊断 / 清理）。 */
  List<MediaAttachmentEntity> findBySessionIdOrderByCreatedAtAsc(String sessionId);

  /** 按运行查（供诊断 / 清理）。 */
  List<MediaAttachmentEntity> findByRunIdOrderByCreatedAtAsc(String runId);
}

package com.qualityos.core.knowledge;

import java.util.List;

/** 按项目 upsert 的测开文档。项目标识只来自 {@code ProjectContextHolder}，不出现在本请求里。 */
public record QaDocumentIngestRequest(
    String sourceKey, QaDocType docType, String version, List<String> tags, String content) {

  public QaDocumentIngestRequest {
    if (sourceKey == null || sourceKey.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "sourceKey 不能为空");
    }
    if (docType == null) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "docType 不能为空");
    }
    sourceKey = sourceKey.trim();
    version = version == null || version.isBlank() ? "1" : version.trim();
    tags = tags == null ? List.of() : List.copyOf(tags);
    if (content == null || content.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "content 不能为空");
    }
  }
}

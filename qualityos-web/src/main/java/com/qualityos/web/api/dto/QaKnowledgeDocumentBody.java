package com.qualityos.web.api.dto;

import java.util.List;

/** 单份测开文档，或包在 {@code documents} 里的一批。项目标识不在请求体里。 */
public record QaKnowledgeDocumentBody(
    String sourceKey,
    String docType,
    String version,
    List<String> tags,
    String content,
    List<QaKnowledgeDocumentBody> documents) {

  public QaKnowledgeDocumentBody {
    tags = tags == null ? List.of() : List.copyOf(tags);
    documents = documents == null ? null : List.copyOf(documents);
  }
}

package com.qualityos.core.knowledge;

/** 在 SQL WHERE 中、LIMIT 之前应用的分块过滤条件。 */
public record QaChunkFilter(String projectId, String docType, String version, String tag) {

  public QaChunkFilter {
    if (projectId == null || projectId.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "projectId 不能为空");
    }
    projectId = projectId.trim();
    docType = blankToNull(docType);
    version = blankToNull(version);
    tag = blankToNull(tag);
  }

  private static String blankToNull(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    return value.trim();
  }
}

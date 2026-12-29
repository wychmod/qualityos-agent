package com.qualityos.core.knowledge;

/** 测开检索请求。没有 projectId 字段，避免模型入参覆盖服务端项目。 */
public record QaKnowledgeSearchRequest(
    String query, String docType, String version, String tag, Integer topK) {

  public static final int DEFAULT_TOP_K = 5;
  public static final int MAX_TOP_K = 10;

  public QaKnowledgeSearchRequest {
    if (query == null || query.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "检索问题不能为空");
    }
    query = query.trim();
    docType = blankToNull(docType);
    version = blankToNull(version);
    tag = blankToNull(tag);
  }

  /** 缺省 5，硬上限 10。 */
  public int effectiveTopK() {
    if (topK == null || topK <= 0) {
      return DEFAULT_TOP_K;
    }
    return Math.min(topK, MAX_TOP_K);
  }

  private static String blankToNull(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    return value.trim();
  }
}

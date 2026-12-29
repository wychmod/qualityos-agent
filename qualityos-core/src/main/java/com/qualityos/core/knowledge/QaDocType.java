package com.qualityos.core.knowledge;

/** 测开知识文档类型。存量 063 文档回填为 {@link #GENERIC}。 */
public enum QaDocType {
  PRD_MARKDOWN,
  OPENAPI_SPEC,
  SQL_DDL,
  DEFECT_HISTORY,
  CODE_SUMMARY,
  GENERIC;

  /** 空白视为未指定；无法识别的名字抛出稳定的请求错误。 */
  public static QaDocType parseOptional(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String name = raw.trim();
    for (QaDocType type : values()) {
      if (type.name().equals(name)) {
        return type;
      }
    }
    throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "不支持的 docType：" + name);
  }
}

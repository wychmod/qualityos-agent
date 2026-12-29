package com.qualityos.core.knowledge;

import java.util.List;

/** 测开检索结果。{@code degradedMode} 为 NONE 或 LEXICAL_ONLY。 */
public record QaKnowledgeSearchResult(
    String projectId, String degradedMode, List<QaKnowledgeHit> hits) {

  public static final String NONE = "NONE";
  public static final String LEXICAL_ONLY = "LEXICAL_ONLY";

  public QaKnowledgeSearchResult {
    hits = hits == null ? List.of() : List.copyOf(hits);
    if (degradedMode == null || degradedMode.isBlank()) {
      degradedMode = NONE;
    }
  }
}

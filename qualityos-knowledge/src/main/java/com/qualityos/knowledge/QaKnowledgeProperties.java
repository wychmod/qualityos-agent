package com.qualityos.knowledge;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code qualityos.knowledge.qa}：片段上限、检索降级与批量上限。缺省即规格默认值。 */
@ConfigurationProperties(prefix = "qualityos.knowledge.qa")
public record QaKnowledgeProperties(
    Integer maxSnippetChars, Boolean fallbackToLexical, Integer batchMax) {

  public static final int DEFAULT_SNIPPET_CHARS = 1200;
  public static final int DEFAULT_BATCH_MAX = 50;

  public int snippetLimit() {
    if (maxSnippetChars == null || maxSnippetChars <= 0) {
      return DEFAULT_SNIPPET_CHARS;
    }
    return maxSnippetChars;
  }

  public boolean lexicalFallback() {
    return fallbackToLexical == null || fallbackToLexical;
  }

  public int batchLimit() {
    if (batchMax == null || batchMax <= 0) {
      return DEFAULT_BATCH_MAX;
    }
    return batchMax;
  }
}

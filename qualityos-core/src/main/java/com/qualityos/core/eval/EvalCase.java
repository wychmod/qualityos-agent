package com.qualityos.core.eval;

import java.util.List;

/** 评测集中的一道题。列表在构造时复制为不可变。 */
public record EvalCase(
    String caseId,
    String datasetId,
    String caseKey,
    String prompt,
    String contextJson,
    String expectedSchema,
    List<String> requiredTools,
    List<String> forbiddenTools,
    List<String> expectedKeywords,
    String rubricJson,
    Integer maxTokens,
    Long maxLatencyMs) {

  public EvalCase {
    requiredTools = requiredTools == null ? List.of() : List.copyOf(requiredTools);
    forbiddenTools = forbiddenTools == null ? List.of() : List.copyOf(forbiddenTools);
    expectedKeywords = expectedKeywords == null ? List.of() : List.copyOf(expectedKeywords);
  }
}

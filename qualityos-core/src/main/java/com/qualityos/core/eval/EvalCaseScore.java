package com.qualityos.core.eval;

import java.util.List;

/** 确定性评分器的一次结果。再评同一条审计必须得到相同的值。 */
public record EvalCaseScore(
    boolean passed,
    double deterministicScore,
    boolean schemaValid,
    boolean requiredToolsHit,
    int forbiddenToolViolations,
    int totalTokens,
    long durationMs,
    List<String> failureReasons) {

  public EvalCaseScore {
    failureReasons = failureReasons == null ? List.of() : List.copyOf(failureReasons);
  }
}

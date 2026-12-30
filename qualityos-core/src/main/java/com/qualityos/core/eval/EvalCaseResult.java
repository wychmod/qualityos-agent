package com.qualityos.core.eval;

import java.util.List;

/** 一道题的得分和审计对账结果。 */
public record EvalCaseResult(
    String resultId,
    String evalRunId,
    String caseId,
    String childRunId,
    boolean passed,
    double deterministicScore,
    Double judgeScore,
    String judgeStatus,
    String judgeDetailsJson,
    double finalScore,
    boolean schemaValid,
    boolean requiredToolsHit,
    int forbiddenToolViolations,
    int totalTokens,
    long durationMs,
    List<String> failureReasons) {

  public EvalCaseResult {
    failureReasons = failureReasons == null ? List.of() : List.copyOf(failureReasons);
    if (judgeStatus == null || judgeStatus.isBlank()) {
      judgeStatus = "SKIPPED";
    }
  }
}

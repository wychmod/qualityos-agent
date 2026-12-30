package com.qualityos.core.eval;

import java.time.Instant;
import java.util.List;

/** 一次评测运行的汇总。 */
public record EvalRun(
    String evalRunId,
    String datasetId,
    String projectId,
    String env,
    String targetType,
    String targetName,
    String baselineEvalRunId,
    EvalGateStatus gateStatus,
    List<String> gateReasons,
    int totalCases,
    int passedCases,
    double passRate,
    double avgScore,
    double avgTokens,
    int forbiddenToolCount,
    Instant startedAt,
    Instant finishedAt) {

  public EvalRun {
    gateReasons = gateReasons == null ? List.of() : List.copyOf(gateReasons);
  }
}

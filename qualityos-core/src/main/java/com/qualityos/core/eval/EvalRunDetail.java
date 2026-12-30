package com.qualityos.core.eval;

import java.util.List;

/** 一次评测运行和逐题结果。 */
public record EvalRunDetail(EvalRun run, List<EvalCaseResult> results) {

  public EvalRunDetail {
    results = results == null ? List.of() : List.copyOf(results);
  }
}

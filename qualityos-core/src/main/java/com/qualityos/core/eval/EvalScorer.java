package com.qualityos.core.eval;

import java.util.List;

/** 确定性评分端口。实现读取审计，不信任模型自报。 */
public interface EvalScorer {

  EvalCaseScore score(EvalCase evalCase, String childRunId, String outputJson, long durationMs);

  /**
   * 按多份审计轨迹打分。工作流目标的模型调用落在各节点子运行上，只按 {@code childRunId} 查会读到空轨迹。
   *
   * <p>默认实现退化为单 runId：既有实现（含测试替身）行为逐项不变。
   *
   * @param auditRunIds 本题审计行的 {@code run_id} 集合（含 {@code childRunId}）
   */
  default EvalCaseScore score(
      EvalCase evalCase,
      List<String> auditRunIds,
      String childRunId,
      String outputJson,
      long durationMs) {
    return score(evalCase, childRunId, outputJson, durationMs);
  }
}

package com.qualityos.core.eval;

/** 确定性评分端口。实现读取审计，不信任模型自报。 */
public interface EvalScorer {

  EvalCaseScore score(EvalCase evalCase, String childRunId, String outputJson, long durationMs);
}

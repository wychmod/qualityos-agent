package com.qualityos.core.eval;

/** 在 {@code RunMode.EVAL} 下重放一道题。生产实现在 boot，测试注入脚本。 */
public interface EvalCaseExecutor {

  EvalCaseExecution execute(EvalCaseExecutionRequest request);

  /** 一道题的重放请求。{@code childRunId} 已由引擎生成，执行器必须沿用它写审计。 */
  record EvalCaseExecutionRequest(
      EvalCase evalCase,
      String childRunId,
      String projectId,
      String env,
      String targetType,
      String targetName,
      String evalRunId) {}

  /** 重放结果。{@code outputJson} 是模型或工作流的文本，评分另读审计。 */
  record EvalCaseExecution(String childRunId, String outputJson, long durationMs) {}
}

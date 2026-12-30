package com.qualityos.core.eval;

import java.util.List;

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

  /**
   * 重放结果。{@code outputJson} 是模型或工作流的文本，评分另读审计。
   *
   * @param auditRunIds 本题审计行的 {@code run_id} 集合。单个 Agent 就是 {@link #childRunId}；工作流目标则是各 Agent 节点
   *     子运行的标识——工作流的模型调用落在节点子运行上，只按 {@code childRunId} 查会读到空轨迹（token 恒 0、禁调工具违规恒
   *     0，门禁失效）。顺序按节点执行顺序，评分只做求和与计数，故结果与顺序无关。
   */
  record EvalCaseExecution(
      String childRunId, String outputJson, long durationMs, List<String> auditRunIds) {

    public EvalCaseExecution {
      List<String> ids =
          new java.util.ArrayList<>(auditRunIds == null ? 2 : auditRunIds.size() + 1);
      if (childRunId != null && !childRunId.isBlank()) {
        ids.add(childRunId);
      }
      if (auditRunIds != null) {
        for (String id : auditRunIds) {
          if (id != null && !id.isBlank() && !ids.contains(id)) {
            ids.add(id);
          }
        }
      }
      auditRunIds = List.copyOf(ids);
    }

    /** 兼容既有三参构造：审计只在 {@code childRunId} 下。 */
    public EvalCaseExecution(String childRunId, String outputJson, long durationMs) {
      this(childRunId, outputJson, durationMs, List.of());
    }
  }
}

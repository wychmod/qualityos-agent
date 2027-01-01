package com.qualityos.core.eval;

import java.util.List;
import java.util.Optional;

/** 评测运行持久化端口。实现在 storage。 */
public interface EvalRunStore {

  void saveRun(EvalRun run, List<EvalCaseResult> results);

  Optional<EvalRun> findRun(String evalRunId);

  List<EvalCaseResult> listResults(String evalRunId);

  /** 按项目与环境倒序分页列出历史评测运行；{@code datasetId} 为空时不过滤评测集。 */
  default List<EvalRun> listRuns(String projectId, String env, String datasetId, int limit) {
    return List.of();
  }
}

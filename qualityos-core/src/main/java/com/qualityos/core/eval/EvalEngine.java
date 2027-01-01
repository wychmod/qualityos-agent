package com.qualityos.core.eval;

import java.util.List;

/** 持久化评测端口。实现是 {@code QaEvalEngineImpl}，与 059 的 {@link EvalRunner} 不是同一个 Bean。 */
public interface EvalEngine {

  EvalDataset importDataset(EvalDataset dataset, List<EvalCase> cases);

  List<EvalDataset> listDatasets(String projectId);

  EvalDataset getDataset(String datasetId);

  /** 读取评测集下的全部题目明细。 */
  default List<EvalCase> listCases(String datasetId) {
    return List.of();
  }

  EvalRunDetail runEval(EvalStartRequest request);

  EvalRunDetail getRun(String evalRunId);

  /** 按项目与环境倒序分页列出历史评测运行；{@code datasetId} 为空时不过滤评测集。 */
  default List<EvalRun> listRuns(String projectId, String env, String datasetId, int limit) {
    return List.of();
  }
}

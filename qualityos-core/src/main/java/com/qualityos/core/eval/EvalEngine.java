package com.qualityos.core.eval;

import java.util.List;

/** 持久化评测端口。实现是 {@code QaEvalEngineImpl}，与 059 的 {@link EvalRunner} 不是同一个 Bean。 */
public interface EvalEngine {

  EvalDataset importDataset(EvalDataset dataset, List<EvalCase> cases);

  List<EvalDataset> listDatasets(String projectId);

  EvalDataset getDataset(String datasetId);

  EvalRunDetail runEval(EvalStartRequest request);

  EvalRunDetail getRun(String evalRunId);
}

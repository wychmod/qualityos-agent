package com.qualityos.core.eval;

import java.util.List;
import java.util.Optional;

/** 评测集持久化端口。实现在 storage。 */
public interface EvalDatasetStore {

  void saveDataset(EvalDataset dataset, List<EvalCase> cases);

  Optional<EvalDataset> findDataset(String datasetId);

  List<EvalDataset> listDatasets(String projectId);

  List<EvalCase> listCases(String datasetId);
}

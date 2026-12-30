package com.qualityos.boot.eval;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseResult;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalDatasetStore;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalRunStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 测试用内存评测库。容量按预期行数预留。 */
final class MemoryEvalStore implements EvalDatasetStore, EvalRunStore {

  private final Map<String, EvalDataset> datasets = new LinkedHashMap<>(8);

  private final Map<String, List<EvalCase>> cases = new LinkedHashMap<>(8);

  private final Map<String, EvalRun> runs = new LinkedHashMap<>(8);

  private final Map<String, List<EvalCaseResult>> results = new LinkedHashMap<>(8);

  @Override
  public void saveDataset(EvalDataset dataset, List<EvalCase> caseRows) {
    datasets.put(dataset.datasetId(), dataset);
    cases.put(dataset.datasetId(), caseRows == null ? List.of() : List.copyOf(caseRows));
  }

  @Override
  public Optional<EvalDataset> findDataset(String datasetId) {
    return Optional.ofNullable(datasets.get(datasetId));
  }

  @Override
  public List<EvalDataset> listDatasets(String projectId) {
    List<EvalDataset> listed = new ArrayList<>();
    for (EvalDataset dataset : datasets.values()) {
      if (dataset.projectId().equals(projectId)) {
        listed.add(dataset);
      }
    }
    return List.copyOf(listed);
  }

  @Override
  public List<EvalCase> listCases(String datasetId) {
    return cases.getOrDefault(datasetId, List.of());
  }

  @Override
  public void saveRun(EvalRun run, List<EvalCaseResult> caseResults) {
    runs.put(run.evalRunId(), run);
    results.put(run.evalRunId(), caseResults == null ? List.of() : List.copyOf(caseResults));
  }

  @Override
  public Optional<EvalRun> findRun(String evalRunId) {
    return Optional.ofNullable(runs.get(evalRunId));
  }

  @Override
  public List<EvalCaseResult> listResults(String evalRunId) {
    return results.getOrDefault(evalRunId, List.of());
  }
}

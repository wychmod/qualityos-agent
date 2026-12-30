package com.qualityos.core.eval;

import java.util.List;
import java.util.Optional;

/** 评测运行持久化端口。实现在 storage。 */
public interface EvalRunStore {

  void saveRun(EvalRun run, List<EvalCaseResult> results);

  Optional<EvalRun> findRun(String evalRunId);

  List<EvalCaseResult> listResults(String evalRunId);
}

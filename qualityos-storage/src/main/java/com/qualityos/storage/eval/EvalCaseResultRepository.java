package com.qualityos.storage.eval;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** eval_case_results 仓库。 */
public interface EvalCaseResultRepository extends JpaRepository<EvalCaseResultEntity, String> {

  List<EvalCaseResultEntity> findByEvalRunIdOrderByCaseIdAsc(String evalRunId);

  void deleteByEvalRunId(String evalRunId);
}

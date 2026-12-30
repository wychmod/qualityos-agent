package com.qualityos.storage.eval;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** eval_case_results 仓库。 */
public interface EvalCaseResultRepository extends JpaRepository<EvalCaseResultEntity, String> {

  List<EvalCaseResultEntity> findByEvalRunIdOrderByCaseIdAsc(String evalRunId);

  void deleteByEvalRunId(String evalRunId);

  @Query(
      "select distinct result.caseId from EvalCaseResultEntity result"
          + " where result.caseId in :caseIds")
  List<String> findReferencedCaseIds(@Param("caseIds") Collection<String> caseIds);
}

package com.qualityos.storage.eval;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** eval_cases 仓库。 */
public interface EvalCaseRepository extends JpaRepository<EvalCaseEntity, String> {

  List<EvalCaseEntity> findByDatasetIdOrderByCaseKeyAsc(String datasetId);

  void deleteByDatasetId(String datasetId);
}

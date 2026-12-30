package com.qualityos.storage.eval;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** eval_datasets 仓库。 */
public interface EvalDatasetRepository extends JpaRepository<EvalDatasetEntity, String> {

  List<EvalDatasetEntity> findByProjectIdOrderByNameAsc(String projectId);
}

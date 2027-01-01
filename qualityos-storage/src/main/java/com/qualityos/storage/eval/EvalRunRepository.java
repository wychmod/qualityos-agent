package com.qualityos.storage.eval;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** eval_runs 仓库。 */
public interface EvalRunRepository extends JpaRepository<EvalRunEntity, String> {

  List<EvalRunEntity> findByProjectIdAndEnvOrderByStartedAtDesc(
      String projectId, String env, Pageable pageable);

  List<EvalRunEntity> findByProjectIdAndEnvAndDatasetIdOrderByStartedAtDesc(
      String projectId, String env, String datasetId, Pageable pageable);
}

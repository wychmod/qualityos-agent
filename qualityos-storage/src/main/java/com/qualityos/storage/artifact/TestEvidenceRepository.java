package com.qualityos.storage.artifact;

import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * {@code test_evidences} 仓储（PRD-Q05）。
 *
 * <p>所有查询都以 {@code (projectId, env)} 为<b>必需</b>条件而不是可选过滤：作用域在入口层已经由 {@code
 * ProjectScopeRequestSupport.reconcile} 收敛成调用方自己的，这里只是照做，不给「不带作用域读全表」留任何入口。
 */
public interface TestEvidenceRepository extends JpaRepository<TestEvidenceEntity, String> {

  List<TestEvidenceEntity> findByProjectIdAndEnvOrderByCreatedAtDesc(
      String projectId, String env, PageRequest pageRequest);

  List<TestEvidenceEntity> findByProjectIdAndEnvAndBuildIdOrderByCreatedAtDesc(
      String projectId, String env, String buildId, PageRequest pageRequest);

  List<TestEvidenceEntity> findByProjectIdAndEnvAndRunIdOrderByCreatedAtDesc(
      String projectId, String env, String runId, PageRequest pageRequest);

  List<TestEvidenceEntity> findByProjectIdAndEnvAndCaseIdOrderByCreatedAtDesc(
      String projectId, String env, String caseId, PageRequest pageRequest);

  List<TestEvidenceEntity> findByProjectIdAndEnvAndRunIdAndBuildIdOrderByCreatedAtDesc(
      String projectId, String env, String runId, String buildId, PageRequest pageRequest);

  List<TestEvidenceEntity> findByRunIdOrderByCreatedAtAsc(String runId);

  /**
   * 按组合条件查询（三个条件都可空）。
   *
   * <p>写成一条 SQL 而不是把四种组合拼成四段 if：DAO 层的方法名会随组合数爆炸，而这里的条件全部是等值 + 空值忽略。
   */
  @Query(
      """
      select e from TestEvidenceEntity e
      where e.projectId = :projectId
        and e.env = :env
        and (:buildId is null or e.buildId = :buildId)
        and (:runId is null or e.runId = :runId)
        and (:caseId is null or e.caseId = :caseId)
      order by e.createdAt desc, e.evidenceId desc
      """)
  List<TestEvidenceEntity> query(
      String projectId,
      String env,
      String buildId,
      String runId,
      String caseId,
      PageRequest pageRequest);
}

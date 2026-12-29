package com.qualityos.storage.artifact;

import com.qualityos.core.artifact.ArtifactConflictException;
import com.qualityos.core.artifact.EvidenceSummaryReader;
import com.qualityos.core.artifact.TestEvidence;
import com.qualityos.core.artifact.TestEvidenceStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link TestEvidenceStore} 的 JPA 实现（PRD-Q05），同时实现回调载荷所需的 {@link EvidenceSummaryReader}。
 *
 * <p>两个端口合并成一个实现类，是因为它们读的是同一张表、同一批列；拆成两个 Bean 只会让装配根多一行，并且多一个「两个实现 可能读到不同数据」的可能。
 */
public class JpaTestEvidenceStore implements TestEvidenceStore, EvidenceSummaryReader {

  private final TestEvidenceRepository repository;

  public JpaTestEvidenceStore(TestEvidenceRepository repository) {
    this.repository = repository;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public TestEvidence insert(TestEvidence evidence) {
    try {
      return repository.saveAndFlush(TestEvidenceEntity.from(evidence)).toDomain();
    } catch (org.springframework.dao.DataAccessException duplicate) {
      if (!com.qualityos.storage.ConstraintViolations.isConstraintViolation(duplicate)) {
        throw duplicate;
      }
      // artifact_id 上有 UNIQUE：同一份受管文件不能被登记成两条证据。
      throw new ArtifactConflictException("该产物已登记为测试证据，不可重复登记");
    }
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<TestEvidence> find(String evidenceId) {
    if (evidenceId == null || evidenceId.isBlank()) {
      return Optional.empty();
    }
    return repository.findById(evidenceId).map(TestEvidenceEntity::toDomain);
  }

  @Override
  @Transactional(readOnly = true)
  public List<TestEvidence> query(
      String projectId, String env, String buildId, String runId, String caseId, int limit) {
    PageRequest page = PageRequest.of(0, Math.max(1, limit));
    return repository
        .query(projectId, env, blankToNull(buildId), blankToNull(runId), blankToNull(caseId), page)
        .stream()
        .map(TestEvidenceEntity::toDomain)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public List<TestEvidence> findByBuildId(String projectId, String env, String buildId, int limit) {
    return query(projectId, env, buildId, null, null, limit);
  }

  @Override
  @Transactional(readOnly = true)
  public List<EvidenceSummaryItem> byRunId(String runId) {
    if (runId == null || runId.isBlank()) {
      return List.of();
    }
    List<TestEvidenceEntity> rows = repository.findByRunIdOrderByCreatedAtAsc(runId);
    List<EvidenceSummaryItem> items = new ArrayList<>(rows.size());
    for (TestEvidenceEntity row : rows) {
      items.add(
          new EvidenceSummaryItem(row.getEvidenceId(), row.getEvidenceType(), row.getSha256()));
    }
    return List.copyOf(items);
  }

  private static String blankToNull(String value) {
    return (value == null || value.isBlank()) ? null : value.trim();
  }
}

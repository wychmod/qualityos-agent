package com.qualityos.core.artifact;

import java.util.List;
import java.util.Optional;

/**
 * 测试证据的持久化端口（PRD-Q05 / FR-006）。
 *
 * <p>查询一律带作用域：{@code projectId} 与 {@code env} 是必填参数而不是过滤项。跨项目读取靠「传别人的作用域」实现不了， 因为入口层已经用 {@code
 * ProjectScopeRequestSupport.reconcile} 把它们钉死成调用方自己的作用域。
 *
 * <p>默认实现返回空，让尚未接入该能力的测试替身保持可编译。
 */
public interface TestEvidenceStore {

  /** 查询条数上限（与 034 预览上限同量级，防止一次把整个证据库读进内存）。 */
  int DEFAULT_LIMIT = 100;

  /**
   * 登记一条证据。
   *
   * @param evidence 已算好 SHA-256 / 体积 / 存储后端的记录
   * @return 落库后的记录
   * @throws ArtifactConflictException 同一 {@code artifactId} 重复登记
   */
  default TestEvidence insert(TestEvidence evidence) {
    return evidence;
  }

  /** 按证据标识查询（含跨项目记录；调用方另行做 {@code matchesProjectScope}）。 */
  default Optional<TestEvidence> find(String evidenceId) {
    return Optional.empty();
  }

  /**
   * 按条件查询，恒按 {@code created_at DESC, evidence_id DESC} 排序。
   *
   * @param projectId 作用域项目（必填）
   * @param env 作用域环境（必填）
   * @param buildId 构建号过滤；{@code null} 不过滤
   * @param runId 运行过滤；{@code null} 不过滤
   * @param caseId 用例过滤；{@code null} 不过滤
   * @param limit 条数上限
   * @return 命中的证据
   */
  default List<TestEvidence> query(
      String projectId, String env, String buildId, String runId, String caseId, int limit) {
    return List.of();
  }

  /** 按构建号完整列出（TC-Q05-05 的查询断言用；作用域必填）。 */
  default List<TestEvidence> findByBuildId(
      String projectId, String env, String buildId, int limit) {
    return query(projectId, env, buildId, null, null, limit);
  }
}

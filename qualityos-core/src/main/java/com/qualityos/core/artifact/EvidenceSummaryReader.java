package com.qualityos.core.artifact;

import java.util.List;

/**
 * 回调载荷里「证据摘要」的读取口（PRD-Q05 / 契约 §2 {@code evidenceSummary}）。
 *
 * <p>放在 core 而实现放在 storage：回调载荷由 {@code WebhookOutbox}（core）组装，证据表在 storage。用窄口而不是直接依赖 {@code
 * TestEvidenceStore}，是因为载荷只需要三个字段，而 {@code TestEvidenceStore} 还带着写入与按构建号查询的职责。
 *
 * <p>实现必须<b>按 runId 精确过滤</b>，不得把同项目其它运行的证据塞进来（那会让接收方以为这些证据属于本次运行）。
 */
@FunctionalInterface
public interface EvidenceSummaryReader {

  /** 无证据时的空实现（未装配证据模块的部署）。 */
  EvidenceSummaryReader NONE = runId -> List.of();

  /**
   * 读取某次运行关联的证据摘要。
   *
   * @param runId 运行标识
   * @return 证据摘要（可为空表；顺序稳定）
   */
  List<EvidenceSummaryItem> byRunId(String runId);

  /**
   * 证据摘要条目（契约 §2）。
   *
   * @param evidenceId 证据标识
   * @param evidenceType 证据类型名
   * @param sha256 内容摘要
   */
  record EvidenceSummaryItem(String evidenceId, String evidenceType, String sha256) {}
}

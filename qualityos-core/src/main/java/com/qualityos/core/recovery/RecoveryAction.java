package com.qualityos.core.recovery;

/** 触发模型尝试或决策记录的恢复动作（对应 llm_calls.recovery_action 与 RECOVERY_STAGE）。 */
public enum RecoveryAction {
  /** 正常初始模型尝试（attemptIndex = 1）。 */
  NONE,
  /** 因 RATE_LIMIT 经受控可取消等待后的重试尝试。 */
  RETRY_AFTER_BACKOFF,
  /** 因 CONTEXT_TOO_LONG 经 019 有界压缩/裁剪后的重试尝试。 */
  COMPRESS_AND_RETRY,
  /** CONTEXT_TOO_LONG 恢复过程中由 019 SessionSummarizer 发起的摘要辅助调用。 */
  SUMMARY_COMPRESSION,
  /** 因 OUTPUT_TRUNCATED（仅纯文本无残缺工具调用）发起的续写尝试。 */
  CONTINUE_TRUNCATED,
  /**
   * 068：结构化输出终态未通过 JSON Schema 校验，回传精确字段路径后发起的纠偏尝试。
   *
   * <p>每次纠偏都是一次独立的物理模型调用，因此单独记一条 {@code llm_calls}（独立 token 与耗时）， {@code attempt_index} 与 {@code
   * recovery_action = STRUCTURED_OUTPUT_REPAIR} 一起落库（V19 的列，零新增迁移）。
   */
  STRUCTURED_OUTPUT_REPAIR,
  /** 仅用于决策与事件：明确终止恢复，不发起追加模型调用。 */
  ABORT
}

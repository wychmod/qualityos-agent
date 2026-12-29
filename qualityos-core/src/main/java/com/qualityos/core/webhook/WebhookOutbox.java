package com.qualityos.core.webhook;

import com.qualityos.core.run.RunRecord;

/**
 * 终态回调的 Outbox 写入点（PRD-Q05 / FR-004）。
 *
 * <p>{@code RunCoordinator} 在<b>赢得唯一终态 CAS 之后</b>调用一次。四条终态路径（自然完成 / 失败 / 取消 / 超时）都经过同一处 {@code
 * finish}，因此「恰好一条记录」由「终态唯一」直接推出，而不是再写一套去重逻辑。
 *
 * <p><b>写失败绝不改变运行结果</b>：回调是副产品，记录写不进去只能是日志，不能让已经落库的终态回滚。启动补偿 （{@code
 * RunStartupReconciler}）负责把漏掉的补上——这也是「先落终态、再落回调」而不是反过来的原因。
 */
@FunctionalInterface
public interface WebhookOutbox {

  /** 未装配时的空实现：运行终态照常，只是不产生回调。 */
  WebhookOutbox NONE = (record, structuredOutput) -> {};

  /**
   * 为一次终态运行写入待投递记录（幂等：同一 runId 至多一条）。
   *
   * @param record 已终态的运行记录；{@code callbackUrl} 为空时实现应直接返回
   * @param structuredOutput 已通过校验的结构化输出；{@code null} 表示不带该键
   */
  void enqueueForTerminal(
      RunRecord record, com.fasterxml.jackson.databind.JsonNode structuredOutput);
}

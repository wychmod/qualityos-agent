package com.qualityos.core.workflow;

/** 一次运行的令牌与时间上限。空字段表示不设该项上限。 */
public record WorkflowBudget(Integer maxTotalTokens, Integer maxTimeoutSeconds) {

  /** 不设上限。 */
  public static WorkflowBudget unlimited() {
    return new WorkflowBudget(null, null);
  }
}

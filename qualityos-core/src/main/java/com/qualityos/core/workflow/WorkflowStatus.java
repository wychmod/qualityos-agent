package com.qualityos.core.workflow;

/** 一次工作流运行的状态。{@code TIMED_OUT} 对应 CLI 退出码 124。 */
public enum WorkflowStatus {
  PENDING,
  RUNNING,
  SUCCEEDED,
  FAILED,
  CANCELLED,
  BUDGET_EXCEEDED,
  TIMED_OUT;

  /** 是否已经有结论，不能再往下执行节点。 */
  public boolean terminal() {
    return this != PENDING && this != RUNNING;
  }
}

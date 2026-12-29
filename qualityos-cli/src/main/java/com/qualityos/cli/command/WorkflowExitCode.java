package com.qualityos.cli.command;

import com.qualityos.core.workflow.WorkflowStatus;

/**
 * {@code qos-agent workflow run} 的退出码。
 *
 * <p>与 {@code qos-agent run} 的退出码不是同一套：{@code 124} 表示工作流超时，{@code 130} 表示已取消。
 */
public final class WorkflowExitCode {

  /** 运行成功。 */
  public static final int SUCCEEDED = 0;

  /** 运行失败，或令牌预算耗尽。 */
  public static final int FAILED = 1;

  /** 参数、变量 JSON、未知工作流或图校验失败。 */
  public static final int INPUT_ERROR = 2;

  /** 运行超时。 */
  public static final int TIMED_OUT = 124;

  /** 运行被取消。 */
  public static final int CANCELLED = 130;

  private WorkflowExitCode() {}

  /** 把终态映射成进程退出码。未结束的状态按失败处理，避免脚本把半成品当成成功。 */
  public static int of(WorkflowStatus status) {
    if (status == null) {
      return FAILED;
    }
    if (status == WorkflowStatus.SUCCEEDED) {
      return SUCCEEDED;
    }
    if (status == WorkflowStatus.TIMED_OUT) {
      return TIMED_OUT;
    }
    if (status == WorkflowStatus.CANCELLED) {
      return CANCELLED;
    }
    return FAILED;
  }
}

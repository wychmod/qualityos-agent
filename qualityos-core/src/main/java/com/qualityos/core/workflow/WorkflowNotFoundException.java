package com.qualityos.core.workflow;

/** 工作流定义或运行不存在。REST 映射为 404。 */
public final class WorkflowNotFoundException extends RuntimeException {

  public WorkflowNotFoundException(String message) {
    super(message);
  }
}

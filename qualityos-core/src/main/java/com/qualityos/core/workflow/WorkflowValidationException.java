package com.qualityos.core.workflow;

/** 图校验失败。REST 映射为 400，且不得写入定义。 */
public final class WorkflowValidationException extends RuntimeException {

  public WorkflowValidationException(String message) {
    super(message);
  }
}

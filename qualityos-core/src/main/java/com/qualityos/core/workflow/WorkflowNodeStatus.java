package com.qualityos.core.workflow;

/** 单个节点一次尝试的状态。 */
public enum WorkflowNodeStatus {
  PENDING,
  RUNNING,
  SUCCEEDED,
  FAILED,
  SKIPPED,
  CANCELLED
}

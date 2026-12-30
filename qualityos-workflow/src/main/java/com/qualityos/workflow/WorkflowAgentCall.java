package com.qualityos.workflow;

import com.qualityos.core.run.RunMode;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 一次 Agent 节点调用。
 *
 * <p>{@code bindChildRun} 必须在阻塞等待模型之前调用，取消才能看到子运行。{@code mode} 透传工作流启动时的运行模式（含 {@link
 * RunMode#EVAL}），节点子运行必须沿用同一隔离级别。
 */
public record WorkflowAgentCall(
    String workflowRunId,
    String nodeId,
    String agentName,
    String outputSchema,
    String prompt,
    String traceId,
    String projectId,
    String env,
    BooleanSupplier cancelled,
    Consumer<String> bindChildRun,
    RunMode mode) {

  public WorkflowAgentCall {
    mode = mode == null ? RunMode.NORMAL : mode;
  }

  /** 既有 10 参兼容构造：默认 {@link RunMode#NORMAL}。 */
  public WorkflowAgentCall(
      String workflowRunId,
      String nodeId,
      String agentName,
      String outputSchema,
      String prompt,
      String traceId,
      String projectId,
      String env,
      BooleanSupplier cancelled,
      Consumer<String> bindChildRun) {
    this(
        workflowRunId,
        nodeId,
        agentName,
        outputSchema,
        prompt,
        traceId,
        projectId,
        env,
        cancelled,
        bindChildRun,
        RunMode.NORMAL);
  }
}

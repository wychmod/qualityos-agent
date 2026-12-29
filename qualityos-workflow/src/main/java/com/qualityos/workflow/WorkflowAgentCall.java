package com.qualityos.workflow;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 一次 Agent 节点调用。
 *
 * <p>{@code bindChildRun} 必须在阻塞等待模型之前调用，取消才能看到子运行。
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
    Consumer<String> bindChildRun) {}

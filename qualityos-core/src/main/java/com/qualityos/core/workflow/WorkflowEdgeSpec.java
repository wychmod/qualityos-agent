package com.qualityos.core.workflow;

/** 普通 DAG 边。这些边必须无环；有界重试不走这里。 */
public record WorkflowEdgeSpec(String from, String to) {}

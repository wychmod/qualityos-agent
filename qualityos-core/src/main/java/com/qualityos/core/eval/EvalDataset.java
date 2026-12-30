package com.qualityos.core.eval;

import java.time.Instant;

/** 一个版本化黄金评测集。 */
public record EvalDataset(
    String datasetId,
    String projectId,
    String name,
    String version,
    EvalTaskType taskType,
    String description,
    Instant createdAt) {}

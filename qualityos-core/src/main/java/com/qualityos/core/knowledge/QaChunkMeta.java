package com.qualityos.core.knowledge;

/** 分块上的测开维度，检索融合之后按 chunk id 回填。 */
public record QaChunkMeta(
    String chunkId,
    String projectId,
    String docType,
    String sourceKey,
    String version,
    String headingPath) {}

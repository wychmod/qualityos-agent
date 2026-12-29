package com.qualityos.core.knowledge;

/** 当前项目下的一条测开文档摘要。 */
public record QaKnowledgeDocumentView(
    String docId,
    String sourceKey,
    String docType,
    String version,
    String sha256,
    int chunkCount) {}

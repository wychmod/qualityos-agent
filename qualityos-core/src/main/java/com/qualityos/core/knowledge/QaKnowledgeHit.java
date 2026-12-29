package com.qualityos.core.knowledge;

/** 一条测开检索命中。snippet 已按配置截断。 */
public record QaKnowledgeHit(
    String sourceKey,
    String docType,
    String version,
    String sectionPath,
    double score,
    String snippet) {}

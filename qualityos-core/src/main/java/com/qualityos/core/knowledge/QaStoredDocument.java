package com.qualityos.core.knowledge;

/** 已落库的测开文档标识与内容哈希，供幂等判断和删除鉴权。 */
public record QaStoredDocument(
    String id,
    String kbId,
    String projectId,
    String docType,
    String sourceKey,
    String version,
    String sha256,
    String tagsJson) {}

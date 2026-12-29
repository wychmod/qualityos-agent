package com.qualityos.web.api.dto;

/** 测开检索请求体。没有 projectId。 */
public record QaKnowledgeSearchBody(
    String query, String docType, String version, String tag, Integer topK) {}

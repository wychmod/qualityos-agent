package com.qualityos.knowledge.parser;

/** 解析器产出的一块完整结构。metadataJson 只含该类型自己的字段。 */
public record QaPreparedChunk(
    String content, String sectionPath, int startLine, int endLine, String metadataJson) {}

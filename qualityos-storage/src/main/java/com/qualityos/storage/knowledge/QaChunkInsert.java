package com.qualityos.storage.knowledge;

import com.qualityos.core.knowledge.KnowledgeChunk;

/** 一条待写入的测开分块及其 metadata_json。 */
public record QaChunkInsert(KnowledgeChunk chunk, String metadataJson) {}

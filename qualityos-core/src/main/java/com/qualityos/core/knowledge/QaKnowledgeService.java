package com.qualityos.core.knowledge;

import java.util.List;

/**
 * 测开知识端口。实现放在 {@code qualityos-knowledge}，core 不反向依赖该模块。
 *
 * <p>所有方法都从 {@code ProjectContextHolder.current()} 读取 projectId。
 */
public interface QaKnowledgeService {

  QaDocumentIngestResult ingest(QaDocumentIngestRequest request);

  List<QaDocumentIngestResult> ingestAll(List<QaDocumentIngestRequest> requests);

  List<QaKnowledgeDocumentView> list(String docType, String version, String sourceKey);

  void delete(String docId);

  QaKnowledgeSearchResult search(QaKnowledgeSearchRequest request);
}

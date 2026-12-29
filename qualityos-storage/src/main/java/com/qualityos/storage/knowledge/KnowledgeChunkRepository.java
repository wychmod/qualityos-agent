package com.qualityos.storage.knowledge;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** knowledge_chunks 仓库。 */
public interface KnowledgeChunkRepository extends JpaRepository<KnowledgeChunkEntity, String> {

  List<KnowledgeChunkEntity> findByGenerationIdOrderByDocPathAscChunkIndexAsc(String generationId);

  List<KnowledgeChunkEntity> findByDocId(String docId);

  void deleteByKbId(String kbId);
}

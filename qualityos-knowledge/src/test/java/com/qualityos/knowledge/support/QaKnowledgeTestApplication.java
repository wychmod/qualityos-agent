package com.qualityos.knowledge.support;

import com.qualityos.storage.knowledge.JdbcKnowledgeChunkStore;
import com.qualityos.storage.knowledge.KnowledgeBaseEntity;
import com.qualityos.storage.knowledge.KnowledgeBaseRepository;
import com.qualityos.storage.knowledge.KnowledgeChunkRepository;
import com.qualityos.storage.knowledge.KnowledgeDocumentRepository;
import com.qualityos.storage.knowledge.KnowledgeEmbeddingRepository;
import com.qualityos.storage.knowledge.KnowledgeGenerationRepository;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;

/** 只拉起知识库 JPA。不扫描 storage 的其它组件。 */
@SpringBootApplication(scanBasePackageClasses = QaKnowledgeTestApplication.class)
@EntityScan(basePackageClasses = KnowledgeBaseEntity.class)
@EnableJpaRepositories(basePackageClasses = KnowledgeBaseRepository.class)
public class QaKnowledgeTestApplication {

  @Bean
  public JdbcKnowledgeChunkStore knowledgeChunkStore(
      KnowledgeBaseRepository knowledgeBases,
      KnowledgeGenerationRepository generations,
      KnowledgeDocumentRepository documents,
      KnowledgeChunkRepository chunks,
      KnowledgeEmbeddingRepository embeddings,
      JdbcTemplate jdbcTemplate) {
    return new JdbcKnowledgeChunkStore(
        knowledgeBases, generations, documents, chunks, embeddings, jdbcTemplate);
  }
}

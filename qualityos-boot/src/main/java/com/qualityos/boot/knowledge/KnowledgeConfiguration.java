package com.qualityos.boot.knowledge;

import com.qualityos.core.knowledge.ChunkStore;
import com.qualityos.core.knowledge.QaKnowledgeService;
import com.qualityos.core.profile.ProfileRegistry;
import com.qualityos.knowledge.EmbeddingProviderRegistry;
import com.qualityos.knowledge.KnowledgeTools;
import com.qualityos.knowledge.LocalKnowledgeBackend;
import com.qualityos.knowledge.MarkdownAwareChunker;
import com.qualityos.knowledge.ProfileKnowledgeBindingServiceImpl;
import com.qualityos.knowledge.QaKnowledgeProperties;
import com.qualityos.knowledge.QaKnowledgeServiceImpl;
import com.qualityos.knowledge.QaKnowledgeTools;
import com.qualityos.knowledge.TwoStageIndexPipeline;
import com.qualityos.knowledge.parser.DocumentParser;
import com.qualityos.knowledge.parser.DocumentSecurityValidator;
import com.qualityos.knowledge.parser.QaDocumentChunkerRouter;
import com.qualityos.storage.knowledge.JdbcKnowledgeChunkStore;
import com.qualityos.storage.knowledge.KnowledgeBaseRepository;
import com.qualityos.storage.knowledge.KnowledgeChunkRepository;
import com.qualityos.storage.knowledge.KnowledgeDocumentRepository;
import com.qualityos.storage.knowledge.KnowledgeEmbeddingRepository;
import com.qualityos.storage.knowledge.KnowledgeGenerationRepository;
import com.qualityos.storage.knowledge.VectorIndexExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** 知识库装配：显式 provider 映射、双方言存储适配器、两段式管线、绑定与只读检索工具。 */
@Configuration
@EnableConfigurationProperties({
  EmbeddingProperties.class,
  KnowledgeProperties.class,
  QaKnowledgeProperties.class
})
public class KnowledgeConfiguration {

  @Bean
  public EmbeddingProviderRegistry embeddingProviderRegistry(EmbeddingProperties properties) {
    return new EmbeddingProviderRegistry(
        properties.enabled(), properties.defaultProvider(), properties.toDefinitions());
  }

  @Bean
  public JdbcKnowledgeChunkStore knowledgeChunkStore(
      KnowledgeBaseRepository knowledgeBases,
      KnowledgeGenerationRepository generations,
      KnowledgeDocumentRepository documents,
      KnowledgeChunkRepository chunks,
      KnowledgeEmbeddingRepository embeddings,
      JdbcTemplate jdbcTemplate,
      ObjectProvider<VectorIndexExtension> vectorExtension) {
    return new JdbcKnowledgeChunkStore(
        knowledgeBases,
        generations,
        documents,
        chunks,
        embeddings,
        jdbcTemplate,
        vectorExtension.getIfAvailable());
  }

  @Bean
  public DocumentSecurityValidator knowledgeDocumentSecurityValidator(
      KnowledgeProperties properties, @Value("${workspace.root:.qualityos}") String workspaceRoot) {
    return new DocumentSecurityValidator(
        properties.resolveImportRoot(workspaceRoot), properties.maxFileBytes());
  }

  @Bean
  public DocumentParser knowledgeDocumentParser() {
    return new DocumentParser();
  }

  @Bean
  public MarkdownAwareChunker markdownAwareChunker(KnowledgeProperties properties) {
    return new MarkdownAwareChunker(
        properties.defaultChunkSize(), properties.defaultChunkOverlap());
  }

  @Bean
  public TwoStageIndexPipeline twoStageIndexPipeline(
      ChunkStore chunkStore,
      EmbeddingProviderRegistry embeddings,
      DocumentSecurityValidator validator,
      DocumentParser parser,
      KnowledgeProperties properties) {
    return new TwoStageIndexPipeline(
        chunkStore, embeddings, validator, parser, properties.pipelineOptions());
  }

  @Bean
  public LocalKnowledgeBackend localKnowledgeBackend(
      ChunkStore chunkStore,
      TwoStageIndexPipeline pipeline,
      EmbeddingProviderRegistry embeddings,
      KnowledgeProperties properties) {
    return new LocalKnowledgeBackend(
        chunkStore,
        pipeline,
        embeddings,
        properties.retrievalOptions(),
        properties.defaultChunkSize(),
        properties.defaultChunkOverlap());
  }

  @Bean
  public ProfileKnowledgeBindingServiceImpl profileKnowledgeBindingService(
      ObjectProvider<ProfileRegistry> profiles, ChunkStore chunkStore) {
    return new ProfileKnowledgeBindingServiceImpl(profiles::getObject, chunkStore);
  }

  @Bean
  public KnowledgeBindingStartupValidator knowledgeBindingStartupValidator(
      ProfileKnowledgeBindingServiceImpl bindings, KnowledgeProperties properties) {
    return new KnowledgeBindingStartupValidator(bindings, properties.validateBindingsOnStartup());
  }

  @Bean
  public QaDocumentChunkerRouter qaDocumentChunkerRouter(
      MarkdownAwareChunker markdownAwareChunker) {
    return new QaDocumentChunkerRouter(markdownAwareChunker);
  }

  @Bean
  public QaKnowledgeService qaKnowledgeService(
      JdbcKnowledgeChunkStore knowledgeChunkStore,
      EmbeddingProviderRegistry embeddingProviderRegistry,
      QaKnowledgeProperties qaKnowledgeProperties,
      QaDocumentChunkerRouter qaDocumentChunkerRouter) {
    return new QaKnowledgeServiceImpl(
        knowledgeChunkStore,
        embeddingProviderRegistry.defaultEmbeddingProvider().orElse(null),
        qaKnowledgeProperties,
        qaDocumentChunkerRouter);
  }

  @Bean
  public QaKnowledgeTools qaKnowledgeTools(
      QaKnowledgeService qaKnowledgeService, QaKnowledgeProperties qaKnowledgeProperties) {
    return new QaKnowledgeTools(qaKnowledgeService, qaKnowledgeProperties);
  }

  @Bean
  public KnowledgeTools knowledgeTools(
      LocalKnowledgeBackend backend,
      ProfileKnowledgeBindingServiceImpl bindings,
      KnowledgeProperties properties) {
    return new KnowledgeTools(backend, bindings, properties.defaultTopK(), properties.maxTopK());
  }
}

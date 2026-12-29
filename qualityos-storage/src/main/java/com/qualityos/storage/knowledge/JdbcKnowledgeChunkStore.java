package com.qualityos.storage.knowledge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.knowledge.ChunkStore;
import com.qualityos.core.knowledge.ChunkStore.EmbeddingConfiguration;
import com.qualityos.core.knowledge.EmbeddingVector;
import com.qualityos.core.knowledge.KnowledgeBase;
import com.qualityos.core.knowledge.KnowledgeBaseStatus;
import com.qualityos.core.knowledge.KnowledgeChunk;
import com.qualityos.core.knowledge.KnowledgeDocument;
import com.qualityos.core.knowledge.KnowledgeDocumentStatus;
import com.qualityos.core.knowledge.KnowledgeEmbedding;
import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import com.qualityos.core.knowledge.KnowledgeGeneration;
import com.qualityos.core.knowledge.KnowledgeGenerationStatus;
import com.qualityos.core.knowledge.KnowledgeIds;
import com.qualityos.core.knowledge.QaChunkFilter;
import com.qualityos.core.knowledge.QaChunkMeta;
import com.qualityos.core.knowledge.QaStoredDocument;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 双方言 ChunkStore：JPA 管行，JdbcTemplate 管 FTS/tsvector 与向量扫描。
 *
 * <p>切代在单个 {@link Transactional} 内先 RETIRE 旧 ACTIVE、再 ACTIVE 目标、最后更新知识库指针；任一失败整体回滚。 生产热路径不含 {@code
 * synchronized}。
 */
public class JdbcKnowledgeChunkStore implements ChunkStore {

  private static final int DEFAULT_LIMIT = 20;
  private static final int GENERATION_ALLOCATION_ATTEMPTS = 5;
  private static final int QA_ID_LIMIT = 64;
  private static final int QA_CHUNK_SIZE = 800;
  private static final int QA_CHUNK_OVERLAP = 120;
  private static final String DEFAULT_PROJECT_ID = "default";
  private static final String DEFAULT_ENV = "local";
  private static final String DEFAULT_DOC_TYPE = "GENERIC";
  private static final String DEFAULT_VERSION = "1";
  private static final String EMPTY_METADATA = "{}";
  private static final String EMPTY_TAGS = "[]";
  private static final String QA_KB_PREFIX = "kb_qa_";
  private static final String QA_GENERATION_PREFIX = "kgen_qa_";
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
  private static final TypeReference<List<String>> TAGS_TYPE = new TypeReference<>() {};

  private final KnowledgeBaseRepository knowledgeBases;
  private final KnowledgeGenerationRepository generations;
  private final KnowledgeDocumentRepository documents;
  private final KnowledgeChunkRepository chunks;
  private final KnowledgeEmbeddingRepository embeddings;
  private final JdbcTemplate jdbc;
  private final VectorIndexExtension vectorExtension;
  private final boolean postgres;
  private final ConcurrentHashMap<String, ReentrantLock> generationLocks =
      new ConcurrentHashMap<>();

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：JdbcTemplate 与 Spring Data 仓库均为容器注入的无状态协作者，本类不暴露字段或内部集合。"
              + "撤销条件：新增返回这些协作者或其内部状态的公开访问器。")
  public JdbcKnowledgeChunkStore(
      KnowledgeBaseRepository knowledgeBases,
      KnowledgeGenerationRepository generations,
      KnowledgeDocumentRepository documents,
      KnowledgeChunkRepository chunks,
      KnowledgeEmbeddingRepository embeddings,
      JdbcTemplate jdbc) {
    this(knowledgeBases, generations, documents, chunks, embeddings, jdbc, null);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：JdbcTemplate 与 Spring Data 仓库均为容器注入的无状态协作者，本类不暴露字段或内部集合。"
              + "撤销条件：新增返回这些协作者或其内部状态的公开访问器。")
  public JdbcKnowledgeChunkStore(
      KnowledgeBaseRepository knowledgeBases,
      KnowledgeGenerationRepository generations,
      KnowledgeDocumentRepository documents,
      KnowledgeChunkRepository chunks,
      KnowledgeEmbeddingRepository embeddings,
      JdbcTemplate jdbc,
      VectorIndexExtension vectorExtension) {
    this.knowledgeBases = knowledgeBases;
    this.generations = generations;
    this.documents = documents;
    this.chunks = chunks;
    this.embeddings = embeddings;
    this.jdbc = jdbc;
    this.vectorExtension = vectorExtension;
    this.postgres = detectPostgres(jdbc);
  }

  @Override
  public KnowledgeBase createKnowledgeBase(KnowledgeBase knowledgeBase) {
    try {
      return toKnowledgeBase(knowledgeBases.saveAndFlush(toEntity(knowledgeBase)));
    } catch (DataIntegrityViolationException conflict) {
      throw new KnowledgeException(
          KnowledgeErrorCode.KNOWLEDGE_BASE_NAME_CONFLICT,
          "知识库名称已存在：" + knowledgeBase.name(),
          false,
          conflict);
    }
  }

  @Override
  public KnowledgeBase updateKnowledgeBase(KnowledgeBase knowledgeBase) {
    KnowledgeBaseEntity entity =
        knowledgeBases
            .findById(knowledgeBase.id())
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND,
                        "知识库不存在：" + knowledgeBase.id()));
    fill(entity, knowledgeBase);
    return toKnowledgeBase(knowledgeBases.saveAndFlush(entity));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public KnowledgeBase updateKnowledgeBaseMetadata(KnowledgeBase knowledgeBase) {
    int updated =
        knowledgeBases.updateMetadata(
            knowledgeBase.id(),
            knowledgeBase.name(),
            knowledgeBase.description(),
            knowledgeBase.chunkSize(),
            knowledgeBase.chunkOverlap(),
            knowledgeBase.status().name(),
            knowledgeBase.updatedAt());
    if (updated == 0) {
      throw new KnowledgeException(
          KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + knowledgeBase.id());
    }
    return findKnowledgeBase(knowledgeBase.id())
        .orElseThrow(
            () ->
                new KnowledgeException(
                    KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + knowledgeBase.id()));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean restoreMetadataIfUnchanged(
      String kbId, KnowledgeBase applied, KnowledgeBase previous, Instant updatedAt) {
    return knowledgeBases.restoreMetadataIfMatches(
            kbId,
            applied.name(),
            applied.description(),
            applied.chunkSize(),
            applied.chunkOverlap(),
            previous.name(),
            previous.description(),
            previous.chunkSize(),
            previous.chunkOverlap(),
            updatedAt)
        == 1;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean compareAndSetEmbedding(
      String kbId,
      EmbeddingConfiguration expected,
      EmbeddingConfiguration updated,
      Instant updatedAt) {
    return knowledgeBases.updateEmbeddingIfMatches(
            kbId,
            expected.provider(),
            expected.model(),
            expected.dimension(),
            updated.provider(),
            updated.model(),
            updated.dimension(),
            updatedAt)
        == 1;
  }

  @Override
  public Optional<KnowledgeBase> findKnowledgeBase(String kbId) {
    return knowledgeBases.findById(kbId).map(JdbcKnowledgeChunkStore::toKnowledgeBase);
  }

  @Override
  public Optional<KnowledgeBase> findKnowledgeBaseByName(String name) {
    return knowledgeBases.findByName(name).map(JdbcKnowledgeChunkStore::toKnowledgeBase);
  }

  @Override
  public List<KnowledgeBase> listKnowledgeBases() {
    return knowledgeBases.findAll().stream().map(JdbcKnowledgeChunkStore::toKnowledgeBase).toList();
  }

  @Override
  public Optional<KnowledgeDocument> findDocumentBySha256(String kbId, String sha256) {
    return documents.findByKbIdAndSha256(kbId, sha256).map(JdbcKnowledgeChunkStore::toDocument);
  }

  @Override
  public Optional<KnowledgeDocument> findDocument(String kbId, String documentId) {
    return documents.findByIdAndKbId(documentId, kbId).map(JdbcKnowledgeChunkStore::toDocument);
  }

  @Override
  public List<KnowledgeDocument> listDocuments(String kbId) {
    return documents.findByKbIdOrderByCreatedAtDesc(kbId).stream()
        .map(JdbcKnowledgeChunkStore::toDocument)
        .toList();
  }

  @Override
  public KnowledgeDocument saveDocument(KnowledgeDocument document) {
    try {
      return toDocument(documents.saveAndFlush(toEntity(document)));
    } catch (DataIntegrityViolationException conflict) {
      throw new KnowledgeException(
          KnowledgeErrorCode.DOCUMENT_DUPLICATE, "同一知识库内已存在相同 SHA-256 文档", false, conflict);
    }
  }

  @Override
  public KnowledgeDocument updateDocumentStatus(
      String documentId, KnowledgeDocumentStatus status, String errorSummary) {
    KnowledgeDocumentEntity entity =
        documents
            .findById(documentId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId));
    entity.setStatus((status == null ? KnowledgeDocumentStatus.PENDING : status).name());
    entity.setErrorSummary(errorSummary);
    entity.setUpdatedAt(Instant.now());
    return toDocument(documents.saveAndFlush(entity));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void deleteDocument(String kbId, String documentId) {
    KnowledgeDocumentEntity entity =
        documents
            .findByIdAndKbId(documentId, kbId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId));
    documents.delete(entity);
    documents.flush();
  }

  @Override
  public KnowledgeGeneration createGeneration(String kbId, Integer embeddingDim) {
    ReentrantLock lock = generationLocks.computeIfAbsent(kbId, ignored -> new ReentrantLock());
    lock.lock();
    try {
      for (int attempt = 1; attempt <= GENERATION_ALLOCATION_ATTEMPTS; attempt++) {
        long next =
            generations
                .findFirstByKbIdOrderByGenerationNoDesc(kbId)
                .map(existing -> existing.getGenerationNo() + 1)
                .orElse(1L);
        KnowledgeGenerationEntity entity = new KnowledgeGenerationEntity();
        entity.setId(KnowledgeIds.newGenerationId());
        entity.setKbId(kbId);
        entity.setGenerationNo(next);
        entity.setStatus(KnowledgeGenerationStatus.BUILDING.name());
        entity.setEmbeddingDim(embeddingDim);
        entity.setDocCount(0);
        entity.setChunkCount(0);
        entity.setCreatedAt(Instant.now());
        try {
          return toGeneration(generations.saveAndFlush(entity));
        } catch (DataIntegrityViolationException conflict) {
          if (attempt == GENERATION_ALLOCATION_ATTEMPTS) {
            throw new KnowledgeException(
                KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代编号分配冲突，请重试", true, conflict);
          }
        }
      }
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代编号分配失败", true);
    } finally {
      lock.unlock();
    }
  }

  @Override
  public Optional<KnowledgeGeneration> findGeneration(String generationId) {
    return generations.findById(generationId).map(JdbcKnowledgeChunkStore::toGeneration);
  }

  @Override
  public List<KnowledgeGeneration> listGenerations(String kbId) {
    return generations.findByKbIdOrderByGenerationNoDesc(kbId).stream()
        .map(JdbcKnowledgeChunkStore::toGeneration)
        .toList();
  }

  @Override
  public Optional<KnowledgeGeneration> activeGeneration(String kbId) {
    return generations
        .findFirstByKbIdAndStatusOrderByGenerationNoDesc(
            kbId, KnowledgeGenerationStatus.ACTIVE.name())
        .map(JdbcKnowledgeChunkStore::toGeneration);
  }

  @Override
  public void saveChunks(List<KnowledgeChunk> values) {
    if (values == null || values.isEmpty()) {
      return;
    }
    chunks.saveAllAndFlush(values.stream().map(JdbcKnowledgeChunkStore::toEntity).toList());
  }

  @Override
  public List<KnowledgeChunk> listChunks(String generationId) {
    return chunks.findByGenerationIdOrderByDocPathAscChunkIndexAsc(generationId).stream()
        .map(JdbcKnowledgeChunkStore::toChunk)
        .toList();
  }

  @Override
  public void saveEmbedding(KnowledgeEmbedding embedding) {
    Integer existingDim = embeddingDimension(embedding.generationId()).orElse(null);
    if (existingDim != null && existingDim != embedding.embeddingDim()) {
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH,
          "同一索引代禁止混存不同维度向量（已有 dim="
              + existingDim
              + "，本次 dim="
              + embedding.embeddingDim()
              + "）；请新建 STAGING 代全量重建",
          false);
    }
    KnowledgeEmbeddingEntity entity =
        embeddings.findById(embedding.chunkId()).orElseGet(KnowledgeEmbeddingEntity::new);
    entity.setChunkId(embedding.chunkId());
    entity.setKbId(embedding.kbId());
    entity.setGenerationId(embedding.generationId());
    entity.setEmbeddingDim(embedding.embeddingDim());
    entity.setVectorBlob(embedding.vector().toLittleEndianBytes());
    embeddings.saveAndFlush(entity);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void deleteEmbeddingsForGeneration(String generationId) {
    embeddings.deleteByGenerationId(generationId);
  }

  @Override
  public void markGenerationReady(
      String generationId, int docCount, int chunkCount, Integer embeddingDim) {
    KnowledgeGenerationEntity entity = requireGeneration(generationId);
    if (!KnowledgeGenerationStatus.ACTIVE.name().equals(entity.getStatus())) {
      entity.setStatus(KnowledgeGenerationStatus.READY.name());
    }
    entity.setDocCount(Math.max(0, docCount));
    entity.setChunkCount(Math.max(0, chunkCount));
    if (embeddingDim != null) {
      entity.setEmbeddingDim(embeddingDim);
    }
    entity.setErrorSummary(null);
    generations.saveAndFlush(entity);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void markGenerationFailed(String generationId, String errorSummary) {
    int updated = generations.markFailedIfNotActive(generationId, trim(errorSummary, 2000));
    if (updated == 0 && !generations.existsById(generationId)) {
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_NOT_READY, "索引代不存在：" + generationId);
    }
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void activateGeneration(
      String kbId, String generationId, String expectedActiveGenerationId) {
    KnowledgeGenerationEntity target = requireGeneration(generationId);
    if (!kbId.equals(target.getKbId())) {
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代不属于目标知识库");
    }
    if (KnowledgeGenerationStatus.ACTIVE.name().equals(target.getStatus())) {
      return;
    }
    if (!KnowledgeGenerationStatus.READY.name().equals(target.getStatus())) {
      throw new KnowledgeException(
          KnowledgeErrorCode.INDEX_NOT_READY, "索引代尚未 READY，拒绝切换：" + generationId);
    }
    generations.retireOtherActive(kbId, generationId);
    target = requireGeneration(generationId);
    target.setStatus(KnowledgeGenerationStatus.ACTIVE.name());
    target.setActivatedAt(Instant.now());
    target.setErrorSummary(null);
    generations.saveAndFlush(target);

    int switched =
        expectedActiveGenerationId == null
            ? knowledgeBases.activateIfNoCurrent(kbId, generationId, Instant.now())
            : knowledgeBases.activateIfCurrent(
                kbId, generationId, expectedActiveGenerationId, Instant.now());
    if (switched == 0) {
      if (!knowledgeBases.existsById(kbId)) {
        throw new KnowledgeException(KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId);
      }
      throw new KnowledgeException(
          KnowledgeErrorCode.INDEX_BUILD_FAILED, "索引代激活冲突：知识库 ACTIVE 指针已由其他写入更新，请基于最新代重试", true);
    }
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void deleteKnowledgeBase(String kbId) {
    KnowledgeBaseEntity base =
        knowledgeBases
            .findById(kbId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId));
    embeddings.deleteByKbId(kbId);
    chunks.deleteByKbId(kbId);
    documents.deleteByKbId(kbId);
    generations.deleteByKbId(kbId);
    knowledgeBases.delete(base);
    knowledgeBases.flush();
  }

  @Override
  public List<KeywordMatch> keywordSearch(String kbId, String query, int limit) {
    return keywordSearch(kbId, query, limit, null);
  }

  /** 带测开维度的关键词检索。过滤条件写在 LIMIT 之前。 */
  public List<KeywordMatch> keywordSearch(
      String kbId, String query, int limit, QaChunkFilter filter) {
    int effectiveLimit = limit <= 0 ? DEFAULT_LIMIT : limit;
    if (postgres) {
      List<KeywordMatch> matches = postgresKeyword(kbId, query, effectiveLimit, filter);
      return matches.isEmpty() ? likeKeyword(kbId, query, effectiveLimit, filter) : matches;
    }
    List<KeywordMatch> matches = sqliteKeyword(kbId, query, effectiveLimit, filter);
    return matches.isEmpty() ? likeKeyword(kbId, query, effectiveLimit, filter) : matches;
  }

  @Override
  public List<VectorMatch> vectorSearch(String kbId, EmbeddingVector query, int limit) {
    if (query == null) {
      return List.of();
    }
    int effectiveLimit = limit <= 0 ? DEFAULT_LIMIT : limit;
    Optional<KnowledgeBase> base = findKnowledgeBase(kbId);
    if (base.isEmpty() || base.get().activeGenerationId() == null) {
      return List.of();
    }
    String generationId = base.get().activeGenerationId();
    if (vectorExtension != null && vectorExtension.supports(kbId)) {
      return vectorExtension.search(kbId, generationId, query, effectiveLimit);
    }
    List<KnowledgeChunk> generationChunks = listChunks(generationId);
    Map<String, KnowledgeChunk> byId = new HashMap<>(Math.max(1, generationChunks.size() * 2));
    for (KnowledgeChunk chunk : generationChunks) {
      byId.put(chunk.id(), chunk);
    }
    List<VectorMatch> matches = new ArrayList<>();
    for (KnowledgeEmbeddingEntity embedding : embeddings.findByGenerationId(generationId)) {
      KnowledgeChunk chunk = byId.get(embedding.getChunkId());
      if (chunk == null || embedding.getEmbeddingDim() != query.dimension()) {
        continue;
      }
      EmbeddingVector vector = EmbeddingVector.fromLittleEndianBytes(embedding.getVectorBlob());
      if (vector.dimension() != query.dimension()) {
        continue;
      }
      matches.add(new VectorMatch(chunk, query.cosine(vector)));
    }
    matches.sort((left, right) -> Double.compare(right.rawScore(), left.rawScore()));
    return matches.size() <= effectiveLimit
        ? List.copyOf(matches)
        : List.copyOf(matches.subList(0, effectiveLimit));
  }

  /** 向量检索先用 SQL 过滤 project / docType / version / tag，再在过滤后的集合上做余弦并取 topK。 */
  public List<VectorMatch> vectorSearch(
      String kbId, EmbeddingVector query, int limit, QaChunkFilter filter) {
    if (query == null || filter == null) {
      return List.of();
    }
    int effectiveLimit = limit <= 0 ? DEFAULT_LIMIT : limit;
    Optional<KnowledgeBase> base = findKnowledgeBase(kbId);
    if (base.isEmpty() || base.get().activeGenerationId() == null) {
      return List.of();
    }
    String generationId = base.get().activeGenerationId();
    Map<String, KnowledgeChunk> byId = filteredChunks(kbId, generationId, filter);
    if (byId.isEmpty()) {
      return List.of();
    }
    List<VectorMatch> matches = new ArrayList<>();
    for (KnowledgeEmbeddingEntity embedding : embeddings.findByGenerationId(generationId)) {
      KnowledgeChunk chunk = byId.get(embedding.getChunkId());
      if (chunk == null || embedding.getEmbeddingDim() != query.dimension()) {
        continue;
      }
      EmbeddingVector vector = EmbeddingVector.fromLittleEndianBytes(embedding.getVectorBlob());
      if (vector.dimension() != query.dimension()) {
        continue;
      }
      matches.add(new VectorMatch(chunk, query.cosine(vector)));
    }
    matches.sort((left, right) -> Double.compare(right.rawScore(), left.rawScore()));
    return matches.size() <= effectiveLimit
        ? List.copyOf(matches)
        : List.copyOf(matches.subList(0, effectiveLimit));
  }

  @Override
  public Optional<Integer> embeddingDimension(String generationId) {
    Optional<KnowledgeGenerationEntity> generation = generations.findById(generationId);
    if (generation.isPresent() && generation.get().getEmbeddingDim() != null) {
      return Optional.of(generation.get().getEmbeddingDim());
    }
    return embeddings
        .findFirstByGenerationId(generationId)
        .map(KnowledgeEmbeddingEntity::getEmbeddingDim);
  }

  @SuppressFBWarnings(
      value = "SQL_INJECTION_SPRING_JDBC",
      justification =
          "确认误报：SQL 文本只追加 QaSearchSql 的固定占位片段，查询值全部经参数绑定。" + "撤销条件：把项目、类型、版本或标签拼进 SQL 文本。")
  private List<KeywordMatch> sqliteKeyword(
      String kbId, String query, int limit, QaChunkFilter filter) {
    String ftsQuery = ftsQuery(query);
    if (ftsQuery.isEmpty()) {
      return List.of();
    }
    QaSearchSql.Clause clause = QaSearchSql.clause(filter, false);
    String sql =
        "SELECT c.*, bm25(knowledge_chunks_fts) AS raw_score "
            + "FROM knowledge_chunks_fts f "
            + "JOIN knowledge_chunks c ON c.rowid = f.rowid "
            + "JOIN knowledge_bases kb ON kb.id = c.kb_id "
            + "WHERE f.kb_id = ? AND c.generation_id = kb.active_generation_id "
            + "AND knowledge_chunks_fts MATCH ? "
            + clause.sql()
            + "ORDER BY raw_score LIMIT ?";
    List<Object> args = new ArrayList<>();
    args.add(kbId);
    args.add(ftsQuery);
    args.addAll(clause.args());
    args.add(limit);
    try {
      return jdbc.query(
          sql,
          args.toArray(),
          (rs, row) -> new KeywordMatch(toChunk(rs), -rs.getDouble("raw_score")));
    } catch (DataAccessException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.SEARCH_FAILED, "关键词检索失败", true, failure);
    }
  }

  @SuppressFBWarnings(
      value = "SQL_INJECTION_SPRING_JDBC",
      justification =
          "确认误报：SQL 文本只追加 QaSearchSql 的固定占位片段，查询值全部经参数绑定。" + "撤销条件：把项目、类型、版本或标签拼进 SQL 文本。")
  private List<KeywordMatch> postgresKeyword(
      String kbId, String query, int limit, QaChunkFilter filter) {
    QaSearchSql.Clause clause = QaSearchSql.clause(filter, true);
    String sql =
        "SELECT c.*, ts_rank_cd(c.search_vector, plainto_tsquery('simple', ?)) AS raw_score "
            + "FROM knowledge_chunks c "
            + "JOIN knowledge_bases kb ON kb.id = c.kb_id "
            + "WHERE c.kb_id = ? AND c.generation_id = kb.active_generation_id "
            + "AND c.search_vector @@ plainto_tsquery('simple', ?) "
            + clause.sql()
            + "ORDER BY raw_score DESC LIMIT ?";
    List<Object> args = new ArrayList<>();
    args.add(query);
    args.add(kbId);
    args.add(query);
    args.addAll(clause.args());
    args.add(limit);
    try {
      return jdbc.query(
          sql,
          args.toArray(),
          (rs, row) -> new KeywordMatch(toChunk(rs), rs.getDouble("raw_score")));
    } catch (DataAccessException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.SEARCH_FAILED, "关键词检索失败", true, failure);
    }
  }

  @SuppressFBWarnings(
      value = "SQL_INJECTION_SPRING_JDBC",
      justification =
          "确认误报：SQL 只拼接固定数量的参数占位符，所有查询词均经 PreparedStatementSetter 绑定，不进入 SQL 文本。"
              + "撤销条件：任一查询值改为字符串拼接。")
  private List<KeywordMatch> likeKeyword(
      String kbId, String query, int limit, QaChunkFilter filter) {
    List<String> parsedTerms = queryTerms(query);
    List<String> terms =
        parsedTerms.isEmpty() ? List.of(query == null ? "" : query.trim()) : parsedTerms;
    QaSearchSql.Clause clause = QaSearchSql.clause(filter, postgres);
    String sql =
        "SELECT c.* FROM knowledge_chunks c "
            + "JOIN knowledge_bases kb ON kb.id = c.kb_id "
            + "WHERE c.kb_id = ? AND c.generation_id = kb.active_generation_id AND ("
            + String.join(
                " OR ",
                java.util.Collections.nCopies(
                    terms.size(), "(LOWER(c.content) LIKE ? OR LOWER(c.heading_path) LIKE ?)"))
            + ") "
            + clause.sql()
            + "ORDER BY c.chunk_index LIMIT ?";
    try {
      return jdbc.query(
          sql,
          statement -> {
            int index = 1;
            statement.setString(index++, kbId);
            for (String term : terms) {
              String pattern = "%" + term.toLowerCase(Locale.ROOT) + "%";
              statement.setString(index++, pattern);
              statement.setString(index++, pattern);
            }
            for (Object arg : clause.args()) {
              statement.setString(index++, (String) arg);
            }
            statement.setInt(index, limit);
          },
          (rs, row) -> new KeywordMatch(toChunk(rs), 1.0d));
    } catch (DataAccessException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.SEARCH_FAILED, "关键词检索失败", true, failure);
    }
  }

  @SuppressFBWarnings(
      value = "SQL_INJECTION_SPRING_JDBC",
      justification =
          "确认误报：SQL 文本只追加 QaSearchSql 的固定占位片段，查询值全部经参数绑定。" + "撤销条件：把项目、类型、版本或标签拼进 SQL 文本。")
  private Map<String, KnowledgeChunk> filteredChunks(
      String kbId, String generationId, QaChunkFilter filter) {
    QaSearchSql.Clause clause = QaSearchSql.clause(filter, postgres);
    String sql =
        "SELECT c.* FROM knowledge_chunks c "
            + "WHERE c.kb_id = ? AND c.generation_id = ? "
            + clause.sql();
    List<Object> args = new ArrayList<>();
    args.add(kbId);
    args.add(generationId);
    args.addAll(clause.args());
    List<KnowledgeChunk> rows = jdbc.query(sql, args.toArray(), (rs, row) -> toChunk(rs));
    Map<String, KnowledgeChunk> byId = new HashMap<>(Math.max(1, rows.size()));
    for (KnowledgeChunk chunk : rows) {
      byId.put(chunk.id(), chunk);
    }
    return byId;
  }

  /** 按项目准备 kb_qa_* 与已激活的 kgen_qa_*。已存在时只补齐作用域列。 */
  @Transactional(rollbackFor = Exception.class)
  public KnowledgeBase ensureQaBase(String projectId, String env) {
    String kbId = qaIdentifier(QA_KB_PREFIX, projectId);
    String generationId = qaIdentifier(QA_GENERATION_PREFIX, projectId);
    if (knowledgeBases.findById(kbId).isEmpty()) {
      createKnowledgeBase(
          new KnowledgeBase(
              kbId,
              kbId,
              "QA " + projectId,
              null,
              null,
              null,
              QA_CHUNK_SIZE,
              QA_CHUNK_OVERLAP,
              null,
              KnowledgeBaseStatus.READY,
              Instant.now(),
              Instant.now()));
    }
    KnowledgeBaseEntity base =
        knowledgeBases
            .findById(kbId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_FOUND, "知识库不存在：" + kbId));
    base.setProjectId(projectId);
    base.setEnv(env == null || env.isBlank() ? DEFAULT_ENV : env);
    if (base.getActiveGenerationId() == null) {
      if (generations.findById(generationId).isEmpty()) {
        KnowledgeGenerationEntity generation = new KnowledgeGenerationEntity();
        generation.setId(generationId);
        generation.setKbId(kbId);
        generation.setGenerationNo(1L);
        generation.setStatus(KnowledgeGenerationStatus.ACTIVE.name());
        generation.setDocCount(0);
        generation.setChunkCount(0);
        generation.setCreatedAt(Instant.now());
        generation.setActivatedAt(Instant.now());
        generations.saveAndFlush(generation);
      }
      base.setActiveGenerationId(generationId);
    }
    return toKnowledgeBase(knowledgeBases.saveAndFlush(base));
  }

  public Optional<QaStoredDocument> findQaDocument(String projectId, String sourceKey) {
    String kbId = qaKnowledgeBaseId(projectId);
    List<QaStoredDocument> rows =
        jdbc.query(
            "SELECT id, kb_id, project_id, doc_type, source_key, version, sha256, tags_json "
                + "FROM knowledge_documents "
                + "WHERE kb_id = ? AND project_id = ? AND source_key = ? AND source_key IS NOT NULL",
            (rs, row) -> storedDocument(rs),
            kbId,
            projectId,
            sourceKey);
    if (rows.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(rows.get(0));
  }

  /** 只认当前项目测开知识库里带 source_key 的文档，063 存量文档与其它项目文档一律不可见。 */
  public Optional<QaStoredDocument> findQaDocumentById(String projectId, String documentId) {
    String kbId = qaKnowledgeBaseId(projectId);
    List<QaStoredDocument> rows =
        jdbc.query(
            "SELECT id, kb_id, project_id, doc_type, source_key, version, sha256, tags_json "
                + "FROM knowledge_documents "
                + "WHERE id = ? AND kb_id = ? AND project_id = ? AND source_key IS NOT NULL",
            (rs, row) -> storedDocument(rs),
            documentId,
            kbId,
            projectId);
    if (rows.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(rows.get(0));
  }

  public List<QaStoredDocument> listQaDocuments(String projectId) {
    String kbId = qaKnowledgeBaseId(projectId);
    return jdbc.query(
        "SELECT id, kb_id, project_id, doc_type, source_key, version, sha256, tags_json "
            + "FROM knowledge_documents "
            + "WHERE kb_id = ? AND project_id = ? AND source_key IS NOT NULL "
            + "ORDER BY created_at DESC",
        (rs, row) -> storedDocument(rs),
        kbId,
        projectId);
  }

  public int countChunks(String documentId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM knowledge_chunks WHERE doc_id = ?", Integer.class, documentId);
    return count == null ? 0 : count;
  }

  public int countChunksContaining(String projectId, String snippet) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM knowledge_chunks WHERE project_id = ? AND content LIKE ?",
            Integer.class,
            projectId,
            "%" + snippet + "%");
    return count == null ? 0 : count;
  }

  public int countOrphanEmbeddings(String projectId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM knowledge_embeddings e "
                + "WHERE e.kb_id = ? AND NOT EXISTS ("
                + "SELECT 1 FROM knowledge_chunks c WHERE c.id = e.chunk_id)",
            Integer.class,
            QA_KB_PREFIX + projectId);
    return count == null ? 0 : count;
  }

  public Optional<QaChunkMeta> findQaChunkMeta(String chunkId) {
    List<QaChunkMeta> rows =
        jdbc.query(
            "SELECT id, project_id, doc_type, source_key, version, heading_path "
                + "FROM knowledge_chunks WHERE id = ?",
            (rs, row) -> chunkMeta(rs),
            chunkId);
    if (rows.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(rows.get(0));
  }

  /** 一次取回整批命中的分块元数据，避免融合后按 chunk 逐条回查。 */
  @SuppressFBWarnings(
      value = "SQL_INJECTION_SPRING_JDBC",
      justification =
          "确认误报：IN 占位符数量只由去重后的 id 个数决定，SQL 文本不拼接任何 id 值。" + "撤销条件：任一 chunk id 进入 SQL 文本。")
  public Map<String, QaChunkMeta> findQaChunkMetas(List<String> chunkIds) {
    if (chunkIds == null || chunkIds.isEmpty()) {
      return Map.of();
    }
    List<String> ids =
        chunkIds.stream().filter(id -> id != null && !id.isBlank()).distinct().toList();
    if (ids.isEmpty()) {
      return Map.of();
    }
    String placeholders = String.join(", ", Collections.nCopies(ids.size(), "?"));
    List<QaChunkMeta> rows =
        jdbc.query(
            "SELECT id, project_id, doc_type, source_key, version, heading_path "
                + "FROM knowledge_chunks WHERE id IN ("
                + placeholders
                + ")",
            ids.toArray(),
            (rs, row) -> chunkMeta(rs));
    Map<String, QaChunkMeta> byId = new HashMap<>(Math.max(1, rows.size() * 2));
    for (QaChunkMeta row : rows) {
      byId.put(row.chunkId(), row);
    }
    return Map.copyOf(byId);
  }

  private static QaChunkMeta chunkMeta(ResultSet rs) throws SQLException {
    return new QaChunkMeta(
        rs.getString("id"),
        rs.getString("project_id"),
        rs.getString("doc_type"),
        rs.getString("source_key"),
        rs.getString("version"),
        rs.getString("heading_path"));
  }

  @Transactional(rollbackFor = Exception.class)
  public void deleteQaDocument(String projectId, String documentId) {
    QaStoredDocument document =
        findQaDocumentById(projectId, documentId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId));
    deleteQaRows(document.id());
  }

  /** 内容未变但 docType / version / tags 变化时只更新元数据，不重建分块与向量。 */
  @Transactional(rollbackFor = Exception.class)
  public void updateQaDocumentMetadata(
      String projectId,
      String documentId,
      String docType,
      String version,
      String tagsJson,
      String documentMetadataJson) {
    QaStoredDocument stored =
        findQaDocumentById(projectId, documentId)
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId));
    KnowledgeDocumentEntity entity =
        documents
            .findById(stored.id())
            .orElseThrow(
                () ->
                    new KnowledgeException(
                        KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在：" + documentId));
    String effectiveTags = tagsJson == null ? EMPTY_TAGS : tagsJson;
    entity.setDocType(docType);
    entity.setVersion(version);
    entity.setTagsJson(effectiveTags);
    entity.setMetadataJson(documentMetadataJson == null ? EMPTY_METADATA : documentMetadataJson);
    entity.setUpdatedAt(Instant.now());
    documents.saveAndFlush(entity);
    List<KnowledgeChunkEntity> rows = chunks.findByDocId(stored.id());
    if (rows.isEmpty()) {
      return;
    }
    List<String> tags = readTags(effectiveTags);
    for (KnowledgeChunkEntity row : rows) {
      row.setDocType(docType);
      row.setVersion(version);
      row.setTagsJson(effectiveTags);
      row.setMetadataJson(rewriteChunkMetadata(row.getMetadataJson(), tags, version));
    }
    chunks.saveAllAndFlush(rows);
  }

  /** 单个短事务：先删旧行，再批量写入新文档、分块和向量。 */
  @Transactional(rollbackFor = Exception.class)
  public void replaceQaDocument(
      String previousDocumentId,
      KnowledgeDocument document,
      String projectId,
      String docType,
      String sourceKey,
      String version,
      String metadataJson,
      String tagsJson,
      List<QaChunkInsert> chunkInserts,
      List<KnowledgeEmbedding> embeddingRows) {
    if (previousDocumentId != null) {
      deleteQaRows(previousDocumentId);
    }
    String effectiveTags = tagsJson == null ? EMPTY_TAGS : tagsJson;
    KnowledgeDocumentEntity entity = toEntity(document);
    entity.setProjectId(projectId);
    entity.setDocType(docType);
    entity.setSourceKey(sourceKey);
    entity.setVersion(version);
    entity.setMetadataJson(metadataJson == null ? EMPTY_METADATA : metadataJson);
    entity.setTagsJson(effectiveTags);
    documents.saveAndFlush(entity);
    if (chunkInserts != null && !chunkInserts.isEmpty()) {
      List<KnowledgeChunkEntity> entities = new ArrayList<>(chunkInserts.size());
      for (QaChunkInsert insert : chunkInserts) {
        KnowledgeChunkEntity chunkEntity = toEntity(insert.chunk());
        chunkEntity.setProjectId(projectId);
        chunkEntity.setDocType(docType);
        chunkEntity.setSourceKey(sourceKey);
        chunkEntity.setVersion(version);
        chunkEntity.setTagsJson(effectiveTags);
        String meta = insert.metadataJson();
        chunkEntity.setMetadataJson(meta == null ? EMPTY_METADATA : meta);
        entities.add(chunkEntity);
      }
      chunks.saveAllAndFlush(entities);
    }
    saveEmbeddings(embeddingRows);
  }

  private void saveEmbeddings(List<KnowledgeEmbedding> rows) {
    if (rows == null || rows.isEmpty()) {
      return;
    }
    Integer existingDim = embeddingDimension(rows.get(0).generationId()).orElse(null);
    List<KnowledgeEmbeddingEntity> entities = new ArrayList<>(rows.size());
    for (KnowledgeEmbedding embedding : rows) {
      if (existingDim != null && existingDim != embedding.embeddingDim()) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_DIMENSION_MISMATCH,
            "同一索引代禁止混存不同维度向量（已有 dim="
                + existingDim
                + "，本次 dim="
                + embedding.embeddingDim()
                + "）；请新建 STAGING 代全量重建",
            false);
      }
      if (existingDim == null) {
        existingDim = embedding.embeddingDim();
      }
      KnowledgeEmbeddingEntity entity = new KnowledgeEmbeddingEntity();
      entity.setChunkId(embedding.chunkId());
      entity.setKbId(embedding.kbId());
      entity.setGenerationId(embedding.generationId());
      entity.setEmbeddingDim(embedding.embeddingDim());
      entity.setVectorBlob(embedding.vector().toLittleEndianBytes());
      entities.add(entity);
    }
    embeddings.saveAllAndFlush(entities);
  }

  private static List<String> readTags(String tagsJson) {
    if (tagsJson == null || tagsJson.isBlank()) {
      return List.of();
    }
    try {
      List<String> tags = MAPPER.readValue(tagsJson, TAGS_TYPE);
      return tags == null ? List.of() : List.copyOf(tags);
    } catch (JsonProcessingException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "标签元数据无法读取", false, failure);
    }
  }

  private static String rewriteChunkMetadata(String current, List<String> tags, String version) {
    Map<String, Object> meta = new LinkedHashMap<>();
    if (current != null && !current.isBlank()) {
      try {
        meta.putAll(MAPPER.readValue(current, MAP_TYPE));
      } catch (JsonProcessingException failure) {
        throw new KnowledgeException(
            KnowledgeErrorCode.INVALID_REQUEST, "分块元数据无法读取", false, failure);
      }
    }
    meta.put("tags", tags);
    meta.put("version", version);
    try {
      return MAPPER.writeValueAsString(meta);
    } catch (JsonProcessingException failure) {
      throw new KnowledgeException(
          KnowledgeErrorCode.INVALID_REQUEST, "分块元数据无法序列化", false, failure);
    }
  }

  private void deleteQaRows(String documentId) {
    List<KnowledgeChunkEntity> rows = chunks.findByDocId(documentId);
    for (KnowledgeChunkEntity row : rows) {
      embeddings.deleteById(row.getId());
    }
    if (!rows.isEmpty()) {
      embeddings.flush();
      chunks.deleteAll(rows);
      chunks.flush();
    }
    if (documents.existsById(documentId)) {
      documents.deleteById(documentId);
      documents.flush();
    }
  }

  private static QaStoredDocument storedDocument(java.sql.ResultSet rs)
      throws java.sql.SQLException {
    return new QaStoredDocument(
        rs.getString("id"),
        rs.getString("kb_id"),
        rs.getString("project_id"),
        rs.getString("doc_type"),
        rs.getString("source_key"),
        rs.getString("version"),
        rs.getString("sha256"),
        rs.getString("tags_json"));
  }

  /** 测开知识库 ID。检索不创建库，只按同一规则算出 ID。 */
  public String qaKnowledgeBaseId(String projectId) {
    return qaIdentifier(QA_KB_PREFIX, projectId);
  }

  private static String qaIdentifier(String prefix, String projectId) {
    String id = prefix + projectId;
    if (id.length() > QA_ID_LIMIT) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "项目标识过长，无法生成知识库 ID");
    }
    return id;
  }

  private KnowledgeGenerationEntity requireGeneration(String generationId) {
    return generations
        .findById(generationId)
        .orElseThrow(
            () ->
                new KnowledgeException(
                    KnowledgeErrorCode.INDEX_NOT_READY, "索引代不存在：" + generationId));
  }

  private static boolean detectPostgres(JdbcTemplate jdbc) {
    try {
      DataSource dataSource = jdbc.getDataSource();
      if (dataSource == null) {
        return false;
      }
      try (var connection = dataSource.getConnection()) {
        return connection
            .getMetaData()
            .getDatabaseProductName()
            .toLowerCase(Locale.ROOT)
            .contains("postgres");
      }
    } catch (SQLException ignored) {
      return false;
    }
  }

  private static String ftsQuery(String query) {
    List<String> terms = queryTerms(query);
    if (terms.isEmpty()) {
      return "";
    }
    List<String> quoted = new ArrayList<>(terms.size());
    for (String term : terms) {
      quoted.add("\"" + term.replace("\"", "") + "\"");
    }
    return String.join(" OR ", quoted);
  }

  private static List<String> queryTerms(String query) {
    if (query == null || query.isBlank()) {
      return List.of();
    }
    Set<String> terms = new LinkedHashSet<>();
    String normalized = query.trim();
    StringBuilder word = new StringBuilder();
    for (int index = 0; index <= normalized.length(); index++) {
      boolean boundary =
          index == normalized.length()
              || (!Character.isLetterOrDigit(normalized.charAt(index))
                  && normalized.charAt(index) != '_');
      if (boundary) {
        if (word.length() > 0) {
          terms.add(word.toString());
          word.setLength(0);
        }
        if (terms.size() >= 8) {
          break;
        }
      } else {
        word.append(normalized.charAt(index));
      }
    }
    return List.copyOf(terms);
  }

  private static KnowledgeBase toKnowledgeBase(KnowledgeBaseEntity entity) {
    return new KnowledgeBase(
        entity.getId(),
        entity.getName(),
        entity.getDescription(),
        entity.getEmbeddingProvider(),
        entity.getEmbeddingModel(),
        entity.getEmbeddingDim(),
        entity.getChunkSize(),
        entity.getChunkOverlap(),
        entity.getActiveGenerationId(),
        parseBaseStatus(entity.getStatus()),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static KnowledgeBaseEntity toEntity(KnowledgeBase value) {
    KnowledgeBaseEntity entity = new KnowledgeBaseEntity();
    fill(entity, value);
    return entity;
  }

  private static void fill(KnowledgeBaseEntity entity, KnowledgeBase value) {
    entity.setId(value.id());
    entity.setName(value.name());
    entity.setDescription(value.description());
    entity.setEmbeddingProvider(value.embeddingProvider());
    entity.setEmbeddingModel(value.embeddingModel());
    entity.setEmbeddingDim(value.embeddingDim());
    entity.setChunkSize(value.chunkSize());
    entity.setChunkOverlap(value.chunkOverlap());
    entity.setActiveGenerationId(value.activeGenerationId());
    entity.setStatus(value.status().name());
    entity.setCreatedAt(value.createdAt());
    entity.setUpdatedAt(value.updatedAt());
    if (entity.getProjectId() == null) {
      entity.setProjectId(DEFAULT_PROJECT_ID);
    }
    if (entity.getEnv() == null) {
      entity.setEnv(DEFAULT_ENV);
    }
  }

  private static KnowledgeBaseStatus parseBaseStatus(String value) {
    try {
      return value == null ? KnowledgeBaseStatus.READY : KnowledgeBaseStatus.valueOf(value);
    } catch (IllegalArgumentException ignored) {
      return KnowledgeBaseStatus.READY;
    }
  }

  private static KnowledgeDocument toDocument(KnowledgeDocumentEntity entity) {
    return new KnowledgeDocument(
        entity.getId(),
        entity.getKbId(),
        entity.getPath(),
        entity.getTitle(),
        entity.getContentType(),
        entity.getSha256(),
        entity.getSizeBytes(),
        parseDocumentStatus(entity.getStatus()),
        entity.getErrorSummary(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static KnowledgeDocumentEntity toEntity(KnowledgeDocument value) {
    KnowledgeDocumentEntity entity = new KnowledgeDocumentEntity();
    entity.setId(value.id());
    entity.setKbId(value.kbId());
    entity.setPath(value.path());
    entity.setTitle(value.title());
    entity.setContentType(value.contentType());
    entity.setSha256(value.sha256());
    entity.setSizeBytes(value.sizeBytes());
    entity.setStatus(value.status().name());
    entity.setErrorSummary(value.errorSummary());
    entity.setCreatedAt(value.createdAt());
    entity.setUpdatedAt(value.updatedAt());
    entity.setProjectId(DEFAULT_PROJECT_ID);
    entity.setDocType(DEFAULT_DOC_TYPE);
    entity.setVersion(DEFAULT_VERSION);
    entity.setMetadataJson(EMPTY_METADATA);
    entity.setTagsJson(EMPTY_TAGS);
    return entity;
  }

  private static KnowledgeDocumentStatus parseDocumentStatus(String value) {
    try {
      return value == null
          ? KnowledgeDocumentStatus.PENDING
          : KnowledgeDocumentStatus.valueOf(value);
    } catch (IllegalArgumentException ignored) {
      return KnowledgeDocumentStatus.PENDING;
    }
  }

  private static KnowledgeGeneration toGeneration(KnowledgeGenerationEntity entity) {
    return new KnowledgeGeneration(
        entity.getId(),
        entity.getKbId(),
        entity.getGenerationNo(),
        parseGenerationStatus(entity.getStatus()),
        entity.getEmbeddingDim(),
        entity.getDocCount(),
        entity.getChunkCount(),
        entity.getErrorSummary(),
        entity.getCreatedAt(),
        entity.getActivatedAt());
  }

  private static KnowledgeGenerationStatus parseGenerationStatus(String value) {
    try {
      return value == null
          ? KnowledgeGenerationStatus.BUILDING
          : KnowledgeGenerationStatus.valueOf(value);
    } catch (IllegalArgumentException ignored) {
      return KnowledgeGenerationStatus.BUILDING;
    }
  }

  private static KnowledgeChunk toChunk(KnowledgeChunkEntity entity) {
    return new KnowledgeChunk(
        entity.getId(),
        entity.getKbId(),
        entity.getGenerationId(),
        entity.getDocId(),
        entity.getDocPath(),
        entity.getTitle(),
        entity.getHeadingPath(),
        entity.getChunkIndex(),
        entity.getStartLine(),
        entity.getEndLine(),
        entity.getStartPage(),
        entity.getEndPage(),
        entity.getContent(),
        entity.getTokenEstimate(),
        entity.getContentSha256());
  }

  private static KnowledgeChunkEntity toEntity(KnowledgeChunk value) {
    KnowledgeChunkEntity entity = new KnowledgeChunkEntity();
    entity.setId(value.id());
    entity.setKbId(value.kbId());
    entity.setGenerationId(value.generationId());
    entity.setDocId(value.docId());
    entity.setDocPath(value.docPath());
    entity.setTitle(value.title());
    entity.setHeadingPath(value.headingPath());
    entity.setChunkIndex(value.chunkIndex());
    entity.setStartLine(value.startLine());
    entity.setEndLine(value.endLine());
    entity.setStartPage(value.startPage());
    entity.setEndPage(value.endPage());
    entity.setContent(value.content());
    entity.setTokenEstimate(value.tokenEstimate());
    entity.setContentSha256(value.contentSha256());
    entity.setProjectId(DEFAULT_PROJECT_ID);
    entity.setDocType(DEFAULT_DOC_TYPE);
    entity.setVersion(DEFAULT_VERSION);
    entity.setMetadataJson(EMPTY_METADATA);
    entity.setTagsJson(EMPTY_TAGS);
    return entity;
  }

  private static KnowledgeChunk toChunk(ResultSet rs) throws SQLException {
    return new KnowledgeChunk(
        rs.getString("id"),
        rs.getString("kb_id"),
        rs.getString("generation_id"),
        rs.getString("doc_id"),
        rs.getString("doc_path"),
        rs.getString("title"),
        rs.getString("heading_path"),
        rs.getInt("chunk_index"),
        rs.getInt("start_line"),
        rs.getInt("end_line"),
        nullableInt(rs, "start_page"),
        nullableInt(rs, "end_page"),
        rs.getString("content"),
        rs.getInt("token_estimate"),
        rs.getString("content_sha256"));
  }

  private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
    Object value = rs.getObject(column);
    return value == null ? null : ((Number) value).intValue();
  }

  private static String trim(String value, int max) {
    if (value == null) {
      return null;
    }
    return value.length() <= max ? value : value.substring(0, max);
  }
}

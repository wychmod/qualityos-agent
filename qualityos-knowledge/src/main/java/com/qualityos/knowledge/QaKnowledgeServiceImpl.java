package com.qualityos.knowledge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.knowledge.ChunkStore.KeywordMatch;
import com.qualityos.core.knowledge.ChunkStore.VectorMatch;
import com.qualityos.core.knowledge.EmbeddingProvider;
import com.qualityos.core.knowledge.EmbeddingVector;
import com.qualityos.core.knowledge.KnowledgeBase;
import com.qualityos.core.knowledge.KnowledgeChunk;
import com.qualityos.core.knowledge.KnowledgeDocument;
import com.qualityos.core.knowledge.KnowledgeDocumentStatus;
import com.qualityos.core.knowledge.KnowledgeEmbedding;
import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import com.qualityos.core.knowledge.KnowledgeIds;
import com.qualityos.core.knowledge.QaChunkFilter;
import com.qualityos.core.knowledge.QaChunkMeta;
import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.core.knowledge.QaDocumentIngestRequest;
import com.qualityos.core.knowledge.QaDocumentIngestResult;
import com.qualityos.core.knowledge.QaKnowledgeDocumentView;
import com.qualityos.core.knowledge.QaKnowledgeHit;
import com.qualityos.core.knowledge.QaKnowledgeSearchRequest;
import com.qualityos.core.knowledge.QaKnowledgeSearchResult;
import com.qualityos.core.knowledge.QaKnowledgeService;
import com.qualityos.core.knowledge.QaStoredDocument;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.core.security.DefaultAccessAuthorizer;
import com.qualityos.core.security.ForbiddenException;
import com.qualityos.core.security.PrincipalContext;
import com.qualityos.knowledge.parser.BoundedYaml;
import com.qualityos.knowledge.parser.QaDocumentChunkerRouter;
import com.qualityos.knowledge.parser.QaPreparedChunk;
import com.qualityos.storage.knowledge.JdbcKnowledgeChunkStore;
import com.qualityos.storage.knowledge.QaChunkInsert;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 测开知识摄取与检索。项目锁只包住知识库准备；嵌入发生在替换事务之外，按 sourceKey 串行。 */
public final class QaKnowledgeServiceImpl implements QaKnowledgeService {

  private static final Logger LOG = LoggerFactory.getLogger(QaKnowledgeServiceImpl.class);
  private static final int SOURCE_KEY_LIMIT = 512;
  private static final int VERSION_LIMIT = 64;
  private static final String MARKDOWN = "text/markdown";
  private static final String YAML = "application/yaml";
  private static final String SQL = "application/sql";
  private static final String JSON = "application/json";
  private static final String PLAIN = "text/plain";
  private static final String DEFAULT_VERSION = "1";
  private static final String EMPTY_TAGS = "[]";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final JdbcKnowledgeChunkStore store;
  private final EmbeddingProvider embeddings;
  private final QaKnowledgeProperties properties;
  private final QaDocumentChunkerRouter router;
  private final ConcurrentHashMap<String, ReentrantLock> projectLocks = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, ReentrantLock> documentLocks = new ConcurrentHashMap<>();

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：ChunkStore、EmbeddingProvider 与切分路由都是注入的共享协作者，本类不返回这些字段。"
              + "撤销条件：新增返回 store、embeddings 或 router 的访问器。")
  public QaKnowledgeServiceImpl(
      JdbcKnowledgeChunkStore store,
      EmbeddingProvider embeddings,
      QaKnowledgeProperties properties,
      QaDocumentChunkerRouter router) {
    this.store = store;
    this.embeddings = embeddings;
    this.properties = properties == null ? new QaKnowledgeProperties(null, null, null) : properties;
    this.router = router;
  }

  @Override
  public QaDocumentIngestResult ingest(QaDocumentIngestRequest request) {
    ProjectContext active = ProjectContextHolder.current();
    KnowledgeBase base =
        withLock(
            projectLock(active.projectId()),
            () -> store.ensureQaBase(active.projectId(), active.env()));
    return withLock(
        documentLock(active.projectId(), request.sourceKey()), () -> write(active, base, request));
  }

  @Override
  public List<QaDocumentIngestResult> ingestAll(List<QaDocumentIngestRequest> requests) {
    if (requests == null || requests.isEmpty()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "documents 不能为空");
    }
    if (requests.size() > properties.batchLimit()) {
      throw new KnowledgeException(
          KnowledgeErrorCode.INVALID_REQUEST, "单批最多 " + properties.batchLimit() + " 份文档");
    }
    List<QaDocumentIngestResult> results = new ArrayList<>(requests.size());
    for (QaDocumentIngestRequest request : requests) {
      results.add(ingest(request));
    }
    return List.copyOf(results);
  }

  @Override
  public List<QaKnowledgeDocumentView> list(String docType, String version, String sourceKey) {
    ProjectContext active = ProjectContextHolder.current();
    QaDocType type = QaDocType.parseOptional(docType);
    String typeName = type == null ? null : type.name();
    String versionFilter = blankToNull(version);
    String sourceFilter = blankToNull(sourceKey);
    List<QaKnowledgeDocumentView> views = new ArrayList<>();
    for (QaStoredDocument document : store.listQaDocuments(active.projectId())) {
      if (matches(document, typeName, versionFilter, sourceFilter)) {
        views.add(view(document));
      }
    }
    return List.copyOf(views);
  }

  @Override
  public void delete(String docId) {
    if (docId == null || docId.isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "docId 不能为空");
    }
    ProjectContext active = ProjectContextHolder.current();
    QaStoredDocument document =
        store
            .findQaDocumentById(active.projectId(), docId.trim())
            .orElseThrow(
                () -> new KnowledgeException(KnowledgeErrorCode.DOCUMENT_NOT_FOUND, "文档不存在"));
    boolean scoped =
        DefaultAccessAuthorizer.matchesProjectScope(
            PrincipalContext.current(), document.projectId(), active.env());
    if (!scoped) {
      throw new ForbiddenException("文档不属于当前项目");
    }
    store.deleteQaDocument(active.projectId(), document.id());
  }

  @Override
  public QaKnowledgeSearchResult search(QaKnowledgeSearchRequest request) {
    ProjectContext active = ProjectContextHolder.current();
    String kbId = store.qaKnowledgeBaseId(active.projectId());
    QaDocType type = QaDocType.parseOptional(request.docType());
    String typeName = type == null ? null : type.name();
    QaChunkFilter filter =
        new QaChunkFilter(active.projectId(), typeName, request.version(), request.tag());
    int topK = request.effectiveTopK();
    List<KeywordMatch> keywords = store.keywordSearch(kbId, request.query(), topK, filter);
    VectorOutcome vectors = vectors(kbId, request.query(), topK, filter);
    List<QaRanker.Ranked> ranked = QaRanker.fuse(keywords, vectors.matches());
    if (ranked.size() > topK) {
      ranked = ranked.subList(0, topK);
    }
    List<String> chunkIds = new ArrayList<>(ranked.size());
    for (QaRanker.Ranked row : ranked) {
      chunkIds.add(row.chunkId());
    }
    Map<String, QaChunkMeta> metas = store.findQaChunkMetas(chunkIds);
    List<QaKnowledgeHit> hits = new ArrayList<>(ranked.size());
    for (QaRanker.Ranked row : ranked) {
      hits.add(toHit(row, metas.get(row.chunkId())));
    }
    String mode =
        vectors.lexicalOnly() ? QaKnowledgeSearchResult.LEXICAL_ONLY : QaKnowledgeSearchResult.NONE;
    return new QaKnowledgeSearchResult(active.projectId(), mode, hits);
  }

  private QaDocumentIngestResult write(
      ProjectContext active, KnowledgeBase base, QaDocumentIngestRequest request) {
    requireLengths(request);
    String sha = KnowledgeHash.sha256Hex(request.content());
    String tagsJson = tagsJson(request.tags());
    Optional<QaStoredDocument> existing =
        store.findQaDocument(active.projectId(), request.sourceKey());
    if (existing.isPresent() && sameHash(sha, existing.get().sha256())) {
      QaStoredDocument current = existing.get();
      if (sameMetadata(current, request, tagsJson)) {
        return new QaDocumentIngestResult(
            current.id(),
            request.sourceKey(),
            QaDocumentIngestResult.SKIPPED_UNCHANGED,
            store.countChunks(current.id()),
            sha);
      }
      store.updateQaDocumentMetadata(
          active.projectId(),
          current.id(),
          request.docType().name(),
          request.version(),
          tagsJson,
          documentMeta(request));
      return new QaDocumentIngestResult(
          current.id(),
          request.sourceKey(),
          QaDocumentIngestResult.UPDATED,
          store.countChunks(current.id()),
          sha);
    }
    String docId = existing.map(QaStoredDocument::id).orElseGet(KnowledgeIds::newDocumentId);
    String generationId = requireGeneration(base);
    List<QaPreparedChunk> prepared =
        router.prepare(
            request.docType(),
            request.content(),
            base.id(),
            generationId,
            docId,
            request.sourceKey());
    List<QaChunkInsert> inserts = buildInserts(prepared, request, base.id(), generationId, docId);
    List<KnowledgeEmbedding> vectors = embedAll(inserts, base.id(), generationId);
    String previous = existing.map(QaStoredDocument::id).orElse(null);
    store.replaceQaDocument(
        previous,
        document(docId, base.id(), request, sha),
        active.projectId(),
        request.docType().name(),
        request.sourceKey(),
        request.version(),
        documentMeta(request),
        tagsJson,
        inserts,
        vectors);
    String status =
        existing.isPresent() ? QaDocumentIngestResult.REPLACED : QaDocumentIngestResult.INDEXED;
    return new QaDocumentIngestResult(docId, request.sourceKey(), status, inserts.size(), sha);
  }

  private static boolean sameMetadata(
      QaStoredDocument current, QaDocumentIngestRequest request, String requestedTagsJson) {
    return current.docType().equals(request.docType().name())
        && current.version().equals(request.version())
        && effectiveTagsJson(current.tagsJson()).equals(requestedTagsJson);
  }

  private static String effectiveTagsJson(String value) {
    return value == null || value.isBlank() ? EMPTY_TAGS : value;
  }

  private static String tagsJson(List<String> tags) {
    try {
      return MAPPER.writeValueAsString(tags == null ? List.of() : tags);
    } catch (JsonProcessingException failure) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "标签无法序列化", false, failure);
    }
  }

  private List<QaChunkInsert> buildInserts(
      List<QaPreparedChunk> prepared,
      QaDocumentIngestRequest request,
      String kbId,
      String generationId,
      String docId) {
    List<QaChunkInsert> inserts = new ArrayList<>(prepared.size());
    int index = 0;
    for (QaPreparedChunk chunk : prepared) {
      String content = chunk.content();
      KnowledgeChunk stored =
          new KnowledgeChunk(
              KnowledgeIds.newChunkId(),
              kbId,
              generationId,
              docId,
              request.sourceKey(),
              request.sourceKey(),
              chunk.sectionPath() == null ? "" : chunk.sectionPath(),
              index,
              Math.max(1, chunk.startLine()),
              Math.max(Math.max(1, chunk.startLine()), chunk.endLine()),
              null,
              null,
              content,
              Math.max(1, content.length() / 4),
              KnowledgeHash.sha256Hex(content));
      inserts.add(new QaChunkInsert(stored, mergeMeta(chunk.metadataJson(), request)));
      index++;
    }
    return inserts;
  }

  private List<KnowledgeEmbedding> embedAll(
      List<QaChunkInsert> inserts, String kbId, String generationId) {
    if (embeddings == null) {
      return List.of();
    }
    List<KnowledgeEmbedding> rows = new ArrayList<>(inserts.size());
    for (QaChunkInsert insert : inserts) {
      rows.add(embedOne(insert.chunk(), kbId, generationId));
    }
    return rows;
  }

  private KnowledgeEmbedding embedOne(KnowledgeChunk chunk, String kbId, String generationId) {
    try {
      EmbeddingVector vector = embeddings.embed(chunk.content());
      return new KnowledgeEmbedding(chunk.id(), kbId, generationId, vector.dimension(), vector);
    } catch (RuntimeException failure) {
      throw new KnowledgeException(
          KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "嵌入失败，已放弃写入", true, failure);
    }
  }

  private VectorOutcome vectors(String kbId, String query, int topK, QaChunkFilter filter) {
    if (embeddings == null) {
      return VectorOutcome.lexical();
    }
    EmbeddingVector vector;
    try {
      vector = embeddings.embed(query);
    } catch (RuntimeException failure) {
      if (!properties.lexicalFallback()) {
        throw new KnowledgeException(
            KnowledgeErrorCode.EMBEDDING_UNAVAILABLE, "检索嵌入失败", true, failure);
      }
      LOG.debug("qa search embedding failed", failure);
      return VectorOutcome.lexical();
    }
    return VectorOutcome.hybrid(store.vectorSearch(kbId, vector, topK, filter));
  }

  private QaKnowledgeHit toHit(QaRanker.Ranked ranked, QaChunkMeta meta) {
    KnowledgeChunk chunk = ranked.chunk();
    String sourceKey = textOr(meta == null ? null : meta.sourceKey(), chunk.docPath());
    String docType = textOr(meta == null ? null : meta.docType(), QaDocType.GENERIC.name());
    String version = textOr(meta == null ? null : meta.version(), DEFAULT_VERSION);
    String section = chunk.headingPath();
    if (section.isBlank() && meta != null && meta.headingPath() != null) {
      section = meta.headingPath();
    }
    return new QaKnowledgeHit(
        sourceKey, docType, version, section, ranked.score(), snippet(chunk.content()));
  }

  private static boolean sameHash(String left, String right) {
    if (left == null || right == null) {
      return false;
    }
    return MessageDigest.isEqual(
        left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
  }

  private static String textOr(String value, String fallback) {
    if (value == null || value.isBlank()) {
      return fallback;
    }
    return value;
  }

  private String snippet(String content) {
    int limit = properties.snippetLimit();
    if (content.length() <= limit) {
      return content;
    }
    return content.substring(0, limit);
  }

  private static String mergeMeta(String metadataJson, QaDocumentIngestRequest request) {
    Map<String, Object> meta = new LinkedHashMap<>();
    if (metadataJson != null && !metadataJson.isBlank()) {
      meta.putAll(BoundedYaml.readObject(metadataJson));
    }
    meta.put("tags", request.tags());
    meta.put("sourceKey", request.sourceKey());
    meta.put("version", request.version());
    return BoundedYaml.write(meta);
  }

  private static String documentMeta(QaDocumentIngestRequest request) {
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("tags", request.tags());
    meta.put("sourceKey", request.sourceKey());
    meta.put("version", request.version());
    meta.put("docType", request.docType().name());
    return BoundedYaml.write(meta);
  }

  private static KnowledgeDocument document(
      String docId, String kbId, QaDocumentIngestRequest request, String sha) {
    Instant now = Instant.now();
    byte[] bytes = request.content().getBytes(StandardCharsets.UTF_8);
    return new KnowledgeDocument(
        docId,
        kbId,
        request.sourceKey(),
        request.sourceKey(),
        contentType(request.docType()),
        sha,
        bytes.length,
        KnowledgeDocumentStatus.INDEXED,
        null,
        now,
        now);
  }

  private static String contentType(QaDocType type) {
    if (type == QaDocType.PRD_MARKDOWN) {
      return MARKDOWN;
    }
    if (type == QaDocType.OPENAPI_SPEC) {
      return YAML;
    }
    if (type == QaDocType.SQL_DDL) {
      return SQL;
    }
    if (type == QaDocType.DEFECT_HISTORY) {
      return JSON;
    }
    if (type == QaDocType.CODE_SUMMARY) {
      return JSON;
    }
    return PLAIN;
  }

  private static void requireLengths(QaDocumentIngestRequest request) {
    if (request.sourceKey().length() > SOURCE_KEY_LIMIT) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "sourceKey 超过 512 字符");
    }
    if (request.version().length() > VERSION_LIMIT) {
      throw new KnowledgeException(KnowledgeErrorCode.INVALID_REQUEST, "version 超过 64 字符");
    }
  }

  private static String requireGeneration(KnowledgeBase base) {
    if (base.activeGenerationId() == null || base.activeGenerationId().isBlank()) {
      throw new KnowledgeException(KnowledgeErrorCode.INDEX_NOT_READY, "测开知识库没有激活代");
    }
    return base.activeGenerationId();
  }

  private QaKnowledgeDocumentView view(QaStoredDocument document) {
    return new QaKnowledgeDocumentView(
        document.id(),
        document.sourceKey(),
        document.docType(),
        document.version(),
        document.sha256(),
        store.countChunks(document.id()));
  }

  private static boolean matches(
      QaStoredDocument document, String typeName, String version, String sourceKey) {
    if (typeName != null && !typeName.equals(document.docType())) {
      return false;
    }
    if (version != null && !version.equals(document.version())) {
      return false;
    }
    return sourceKey == null || sourceKey.equals(document.sourceKey());
  }

  private static String blankToNull(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    return value.trim();
  }

  private ReentrantLock projectLock(String projectId) {
    return projectLocks.computeIfAbsent(projectId, key -> new ReentrantLock());
  }

  private ReentrantLock documentLock(String projectId, String sourceKey) {
    String key = projectId + "\u0000" + sourceKey;
    return documentLocks.computeIfAbsent(key, ignored -> new ReentrantLock());
  }

  private static <T> T withLock(ReentrantLock lock, Supplier<T> action) {
    lock.lock();
    try {
      return action.get();
    } finally {
      lock.unlock();
    }
  }

  private record VectorOutcome(boolean lexicalOnly, List<VectorMatch> matches) {
    private static VectorOutcome lexical() {
      return new VectorOutcome(true, List.of());
    }

    private static VectorOutcome hybrid(List<VectorMatch> matches) {
      return new VectorOutcome(false, matches == null ? List.of() : matches);
    }
  }
}

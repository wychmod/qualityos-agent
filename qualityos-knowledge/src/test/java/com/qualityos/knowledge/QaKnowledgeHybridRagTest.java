package com.qualityos.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.knowledge.EmbeddingProvider;
import com.qualityos.core.knowledge.EmbeddingVector;
import com.qualityos.core.knowledge.KnowledgeErrorCode;
import com.qualityos.core.knowledge.KnowledgeException;
import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.core.knowledge.QaDocumentIngestRequest;
import com.qualityos.core.knowledge.QaDocumentIngestResult;
import com.qualityos.core.knowledge.QaKnowledgeHit;
import com.qualityos.core.knowledge.QaKnowledgeSearchRequest;
import com.qualityos.core.knowledge.QaKnowledgeSearchResult;
import com.qualityos.core.knowledge.QaStoredDocument;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.knowledge.parser.QaDocumentChunkerRouter;
import com.qualityos.knowledge.support.QaKnowledgeTestApplication;
import com.qualityos.storage.knowledge.JdbcKnowledgeChunkStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** TC-Q08-02 / 03 / 06：混合检索、版本替换和嵌入失败。 */
@SpringBootTest(classes = QaKnowledgeTestApplication.class)
class QaKnowledgeHybridRagTest {

  private static final String ORDER = "order";
  private static final String POLICY = "policy";
  private static final String PAYFAIL = "payfail";
  private static final String DEFECT_KEY = "defect/pay.yaml";
  private static final String REFUND_KEY = "prd/refund.md";
  private static final String CHECKOUT_KEY = "prd/checkout.md";
  private static final QaKnowledgeProperties PROPERTIES = new QaKnowledgeProperties(1200, true, 50);

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.datasource.hikari.data-source-properties.journal_mode", () -> "WAL");
    registry.add("spring.datasource.hikari.data-source-properties.busy_timeout", () -> "5000");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  @Autowired private JdbcKnowledgeChunkStore store;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("TC-Q08-02 精确码、同义词和 docType 预过滤都命中预期文档")
  void hybridSearchRanksExpectedDocuments() {
    CountingEmbedding embeddings = new CountingEmbedding(new MockEmbeddingProvider());
    QaKnowledgeServiceImpl service = service(embeddings);
    try (ProjectContextHolder.Scope ignored = open(ORDER)) {
      for (QaDocumentIngestRequest request : fixture()) {
        service.ingest(request);
      }
      QaKnowledgeHit exact = first(service, "ERR_PAY_9001", null);
      QaKnowledgeHit synonym = first(service, "reimbursement", null);
      QaKnowledgeSearchResult filtered =
          service.search(
              new QaKnowledgeSearchRequest(
                  "SHARED_CHECKOUT_TOKEN", "DEFECT_HISTORY", null, null, 5));

      assertThat(exact.sourceKey()).isEqualTo(DEFECT_KEY);
      assertThat(exact.docType()).isEqualTo(QaDocType.DEFECT_HISTORY.name());
      assertThat(exact.sectionPath()).isNotBlank();
      assertThat(exact.snippet()).contains("ERR_PAY_9001");
      assertThat(synonym.sourceKey()).isEqualTo(REFUND_KEY);
      assertThat(filtered.degradedMode()).isEqualTo(QaKnowledgeSearchResult.NONE);
      assertThat(filtered.hits()).isNotEmpty();
      assertThat(filtered.hits()).extracting(QaKnowledgeHit::sourceKey).contains(DEFECT_KEY);
      assertThat(filtered.hits())
          .extracting(QaKnowledgeHit::sourceKey)
          .doesNotContain(CHECKOUT_KEY);
    }
  }

  @Test
  @DisplayName("TC-Q08-03 相同字节零嵌入，新版本清掉旧块，删除后检索为空")
  void reimportReplaceAndDelete() {
    CountingEmbedding embeddings = new CountingEmbedding(new MockEmbeddingProvider());
    QaKnowledgeServiceImpl service = service(embeddings);
    QaDocumentIngestRequest first =
        new QaDocumentIngestRequest(
            "prd/window.md",
            QaDocType.PRD_MARKDOWN,
            "1",
            List.of("policy"),
            "# Window\n\nThe return window is 7 days for this policy.");
    try (ProjectContextHolder.Scope ignored = open(POLICY)) {
      QaDocumentIngestResult indexed = service.ingest(first);
      int calls = embeddings.calls.get();
      QaDocumentIngestResult skipped = service.ingest(first);
      assertThat(skipped.status()).isEqualTo(QaDocumentIngestResult.SKIPPED_UNCHANGED);
      assertThat(embeddings.calls.get()).isEqualTo(calls);

      QaDocumentIngestResult replaced =
          service.ingest(
              new QaDocumentIngestRequest(
                  "prd/window.md",
                  QaDocType.PRD_MARKDOWN,
                  "2",
                  List.of("policy"),
                  "# Window\n\nThe return window is 15 days for this policy."));
      assertThat(replaced.status()).isEqualTo(QaDocumentIngestResult.REPLACED);
      assertThat(store.countChunksContaining(POLICY, "7 days")).isZero();
      assertThat(store.countOrphanEmbeddings(POLICY)).isZero();
      assertThat(first(service, "15 days", null).version()).isEqualTo("2");

      service.delete(indexed.docId());
      QaKnowledgeSearchResult empty =
          service.search(new QaKnowledgeSearchRequest("15 days", null, null, null, 5));
      assertThat(empty.hits()).isEmpty();
    }
  }

  @Test
  @DisplayName("TC-Q08-06 嵌入失败放弃写入，已索引文档检索降级为 LEXICAL_ONLY")
  void embeddingFailureAbortsAndSearchDegrades() {
    CountingEmbedding embeddings = new CountingEmbedding(new MockEmbeddingProvider());
    QaKnowledgeServiceImpl service = service(embeddings);
    QaDocumentIngestRequest defect =
        new QaDocumentIngestRequest(
            DEFECT_KEY,
            QaDocType.DEFECT_HISTORY,
            "1",
            List.of("pay"),
            """
            - defectId: D-9001
              severity: HIGH
              module: pay
              fixCommit: abc
              detail: checkout failed with ERR_PAY_9001
            """);
    try (ProjectContextHolder.Scope ignored = open(PAYFAIL)) {
      embeddings.failing = true;
      assertThatThrownBy(() -> service.ingest(defect))
          .isInstanceOf(KnowledgeException.class)
          .extracting(ex -> ((KnowledgeException) ex).code())
          .isEqualTo(KnowledgeErrorCode.EMBEDDING_UNAVAILABLE);
      assertThat(store.listQaDocuments(PAYFAIL)).isEmpty();

      embeddings.failing = false;
      service.ingest(defect);
      embeddings.failing = true;
      QaKnowledgeSearchResult degraded =
          service.search(new QaKnowledgeSearchRequest("ERR_PAY_9001", null, null, null, 5));
      assertThat(degraded.degradedMode()).isEqualTo(QaKnowledgeSearchResult.LEXICAL_ONLY);
      assertThat(degraded.hits()).extracting(QaKnowledgeHit::sourceKey).contains(DEFECT_KEY);
    }
  }

  @Test
  @DisplayName("tag/version 精确过滤：大小写敏感、引号/反斜杠可命中、解析器元数据不误命中")
  void tagAndVersionFiltersAreExactAndIgnoreParserMetadata() {
    QaKnowledgeServiceImpl service = service(new MockEmbeddingProvider());
    String project = "filterproj";
    try (ProjectContextHolder.Scope ignored = open(project)) {
      service.ingest(defectDoc("filters/d1.yaml", "1", List.of("pay"), "pay"));
      service.ingest(defectDoc("filters/d2.yaml", "1", List.of("Pay"), "pay"));
      service.ingest(
          new QaDocumentIngestRequest(
              "filters/d3.md",
              QaDocType.PRD_MARKDOWN,
              "1",
              List.of("quoted\"tag", "back\\slash"),
              "# Escaped\n\nfiltertoken d3"));
      service.ingest(
          new QaDocumentIngestRequest(
              "filters/d4.md",
              QaDocType.PRD_MARKDOWN,
              "1",
              List.of("v1"),
              "# TagV1\n\nfiltertoken d4"));
      service.ingest(
          new QaDocumentIngestRequest(
              "filters/d5.md",
              QaDocType.PRD_MARKDOWN,
              "v1",
              List.of("other"),
              "# VersionOnly\n\nfiltertoken d5"));
      service.ingest(
          new QaDocumentIngestRequest(
              "filters/d6.md",
              QaDocType.PRD_MARKDOWN,
              "2",
              List.of("pay"),
              "# PayV2\n\nfiltertoken d6"));
      service.ingest(defectDoc("filters/d7.yaml", "1", List.of("billing"), "pay"));

      assertThat(search(service, "filtertoken", null, null, "pay"))
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactlyInAnyOrder("filters/d1.yaml", "filters/d6.md")
          .doesNotContain("filters/d2.yaml", "filters/d7.yaml");
      assertThat(search(service, "filtertoken", null, null, "Pay"))
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("filters/d2.yaml");
      assertThat(search(service, "filtertoken", null, null, "module")).isEmpty();
      assertThat(search(service, "filtertoken", null, null, "v1"))
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("filters/d4.md")
          .doesNotContain("filters/d5.md");
      assertThat(search(service, "filtertoken", null, null, "quoted\"tag"))
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("filters/d3.md");
      assertThat(search(service, "filtertoken", null, null, "back\\slash"))
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("filters/d3.md");
      assertThat(search(service, "filtertoken", null, "2", "pay"))
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("filters/d6.md");
      assertThat(search(service, "filtertoken", "DEFECT_HISTORY", "1", "pay"))
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("filters/d1.yaml");
    }
  }

  @Test
  @DisplayName("相同内容仅改 version/tags/docType 时无嵌入增量，更新后按新条件命中")
  void sameContentMetadataChangeUpdatesWithoutReembedding() {
    CountingEmbedding embeddings = new CountingEmbedding(new MockEmbeddingProvider());
    QaKnowledgeServiceImpl service = service(embeddings);
    String project = "metaproj";
    QaDocumentIngestRequest first =
        new QaDocumentIngestRequest(
            "meta/window.md",
            QaDocType.PRD_MARKDOWN,
            "1",
            List.of("alpha"),
            "# Window\n\nMETATOKEN return window.");
    try (ProjectContextHolder.Scope ignored = open(project)) {
      QaDocumentIngestResult indexed = service.ingest(first);
      int calls = embeddings.calls.get();
      QaDocumentIngestResult updated =
          service.ingest(
              new QaDocumentIngestRequest(
                  "meta/window.md",
                  QaDocType.GENERIC,
                  "2",
                  List.of("beta"),
                  "# Window\n\nMETATOKEN return window."));
      assertThat(updated.status()).isEqualTo(QaDocumentIngestResult.UPDATED);
      assertThat(updated.docId()).isEqualTo(indexed.docId());
      assertThat(embeddings.calls.get()).isEqualTo(calls);
      assertThat(search(service, "METATOKEN", "GENERIC", "2", "beta"))
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("meta/window.md");
      assertThat(search(service, "METATOKEN", "PRD_MARKDOWN", null, null)).isEmpty();
      assertThat(search(service, "METATOKEN", null, "1", "alpha")).isEmpty();

      QaStoredDocument stored = store.findQaDocument(project, "meta/window.md").orElseThrow();
      assertThat(stored.docType()).isEqualTo("GENERIC");
      assertThat(stored.version()).isEqualTo("2");
      assertThat(stored.tagsJson()).isEqualTo("[\"beta\"]");
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM knowledge_chunks WHERE doc_id = ? "
                      + "AND doc_type = 'GENERIC' AND version = '2' AND tags_json = ?",
                  Integer.class,
                  stored.id(),
                  "[\"beta\"]"))
          .isEqualTo(indexed.chunkCount());

      calls = embeddings.calls.get();
      assertThat(
              service
                  .ingest(
                      new QaDocumentIngestRequest(
                          "meta/window.md",
                          QaDocType.GENERIC,
                          "2",
                          List.of("beta"),
                          "# Window\n\nMETATOKEN return window."))
                  .status())
          .isEqualTo(QaDocumentIngestResult.SKIPPED_UNCHANGED);
      assertThat(embeddings.calls.get()).isEqualTo(calls);
    }
  }

  @Test
  @DisplayName("QA DELETE 拒绝 063 存量文档与其它知识库文档，原行保留")
  void qaDeleteRejectsLegacy063Document() {
    QaKnowledgeServiceImpl service = service(new MockEmbeddingProvider());
    jdbc.update(
        "INSERT INTO knowledge_bases (id, name, chunk_size, chunk_overlap, status, created_at, "
            + "updated_at, project_id, env) VALUES ('kb_legacy063', 'legacy063', 800, 120, "
            + "'READY', 1, 1, 'default', 'local')");
    jdbc.update(
        "INSERT INTO knowledge_documents (id, kb_id, path, title, content_type, sha256, "
            + "size_bytes, status, created_at, updated_at, project_id, doc_type, source_key, "
            + "version, metadata_json) VALUES ('legacy-doc', 'kb_legacy063', 'legacy.md', "
            + "'legacy', 'text/markdown', 'legacysha', 6, 'INDEXED', 1, 1, 'default', "
            + "'GENERIC', NULL, '1', '{}')");
    jdbc.update(
        "INSERT INTO knowledge_chunks (id, kb_id, generation_id, doc_id, doc_path, title, "
            + "heading_path, chunk_index, start_line, end_line, content, token_estimate, "
            + "content_sha256, project_id, doc_type, source_key, version, metadata_json) "
            + "VALUES ('legacy-chunk', 'kb_legacy063', 'kgen_legacy', 'legacy-doc', "
            + "'legacy.md', 'legacy', '', 0, 1, 1, 'legacy body', 2, 'chunksha', 'default', "
            + "'GENERIC', NULL, '1', '{}')");
    try (ProjectContextHolder.Scope ignored = open("default")) {
      assertThatThrownBy(() -> service.delete("legacy-doc"))
          .isInstanceOf(KnowledgeException.class)
          .extracting(ex -> ((KnowledgeException) ex).code())
          .isEqualTo(KnowledgeErrorCode.DOCUMENT_NOT_FOUND);
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM knowledge_documents WHERE id = 'legacy-doc'",
                  Integer.class))
          .isEqualTo(1);
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM knowledge_chunks WHERE doc_id = 'legacy-doc'",
                  Integer.class))
          .isEqualTo(1);
    }
  }

  private static QaDocumentIngestRequest defectDoc(
      String key, String version, List<String> tags, String module) {
    return new QaDocumentIngestRequest(
        key,
        QaDocType.DEFECT_HISTORY,
        version,
        tags,
        """
        - defectId: D-filter
          severity: HIGH
          module: %s
          fixCommit: abc
          detail: filtertoken defect
        """
            .formatted(module));
  }

  private static List<QaKnowledgeHit> search(
      QaKnowledgeServiceImpl service, String query, String docType, String version, String tag) {
    return service.search(new QaKnowledgeSearchRequest(query, docType, version, tag, 10)).hits();
  }

  private QaKnowledgeServiceImpl service(EmbeddingProvider embeddings) {
    return new QaKnowledgeServiceImpl(
        store, embeddings, PROPERTIES, new QaDocumentChunkerRouter(new MarkdownAwareChunker()));
  }

  private static QaKnowledgeHit first(
      QaKnowledgeServiceImpl service, String query, String docType) {
    QaKnowledgeSearchResult result =
        service.search(new QaKnowledgeSearchRequest(query, docType, null, null, 5));
    assertThat(result.hits()).isNotEmpty();
    return result.hits().get(0);
  }

  private static ProjectContextHolder.Scope open(String projectId) {
    return ProjectContextHolder.open(new ProjectContext(projectId, "local"));
  }

  private static List<QaDocumentIngestRequest> fixture() {
    List<QaDocumentIngestRequest> documents = new ArrayList<>();
    documents.add(
        new QaDocumentIngestRequest(
            DEFECT_KEY,
            QaDocType.DEFECT_HISTORY,
            "1",
            List.of("pay"),
            """
            - defectId: D-9001
              severity: HIGH
              module: pay
              fixCommit: abc
              detail: checkout failed with ERR_PAY_9001 and SHARED_CHECKOUT_TOKEN
            """));
    documents.add(
        new QaDocumentIngestRequest(
            REFUND_KEY,
            QaDocType.PRD_MARKDOWN,
            "1",
            List.of("billing"),
            "# Refund\n\nCustomers can request a refund."));
    documents.add(
        new QaDocumentIngestRequest(
            CHECKOUT_KEY,
            QaDocType.PRD_MARKDOWN,
            "1",
            List.of("checkout"),
            "# Checkout\n\nUses SHARED_CHECKOUT_TOKEN only."));
    for (int index = 1; index <= 12; index++) {
      documents.add(
          new QaDocumentIngestRequest(
              "notes/filler-" + index + ".md",
              QaDocType.PRD_MARKDOWN,
              "1",
              List.of("notes"),
              "# Notes " + index + "\n\nWidget cable spool number " + index + "."));
    }
    return documents;
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("qualityos-qa-knowledge-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static final class CountingEmbedding implements EmbeddingProvider {
    private final EmbeddingProvider delegate;
    private final AtomicInteger calls = new AtomicInteger();
    private volatile boolean failing;

    private CountingEmbedding(EmbeddingProvider delegate) {
      this.delegate = delegate;
    }

    @Override
    public String name() {
      return delegate.name();
    }

    @Override
    public String model() {
      return delegate.model();
    }

    @Override
    public int dimension() {
      return delegate.dimension();
    }

    @Override
    public EmbeddingVector embed(String text) {
      if (failing) {
        throw new IllegalStateException("embedding down");
      }
      calls.incrementAndGet();
      return delegate.embed(text);
    }
  }
}

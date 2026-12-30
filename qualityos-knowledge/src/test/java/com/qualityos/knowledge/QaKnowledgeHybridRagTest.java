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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** TC-Q08-02 / 03 / 06：混合检索、版本替换和嵌入失败。 */
@SpringBootTest(classes = QaKnowledgeTestApplication.class)
class QaKnowledgeHybridRagTest {

  private static final String ORDER = "order";
  private static final String POLICY = "policy";
  private static final String PAYFAIL = "payfail";
  private static final String TAGPROBE = "tagprobe";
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
  @DisplayName("TC-Q08-02 tag 过滤只匹配 tags 数组，不误命中 version/sourceKey 的值")
  void tagFilterMatchesTagsOnly() {
    CountingEmbedding embeddings = new CountingEmbedding(new MockEmbeddingProvider());
    QaKnowledgeServiceImpl service = service(embeddings);
    try (ProjectContextHolder.Scope ignored = open(TAGPROBE)) {
      service.ingest(
          new QaDocumentIngestRequest(
              "tag/doc.md",
              QaDocType.PRD_MARKDOWN,
              "1",
              List.of("billing"),
              "# Billing\n\ninvoice widget alpha"));

      assertThat(searchTagged(service, "billing").hits()).hasSize(1);
      assertThat(searchTagged(service, "nope").hits()).isEmpty();
      // metadata_json 同时存了 version="1" 与 sourceKey="tag/doc.md"；它们不是标签，不能当标签命中。
      assertThat(searchTagged(service, "1").hits()).isEmpty();
      assertThat(searchTagged(service, "tag/doc.md").hits()).isEmpty();
      // 标签必须整元素相等：bill 是 billing 的前缀，不能命中。
      assertThat(searchTagged(service, "bill").hits()).isEmpty();

      // 多标签文档的中间元素也要能命中（前面是逗号、后面是逗号）。
      service.ingest(
          new QaDocumentIngestRequest(
              "tag/multi.md",
              QaDocType.PRD_MARKDOWN,
              "1",
              List.of("alpha", "billing", "zeta"),
              "# Multi\n\ninvoice widget beta"));
      assertThat(searchTagged(service, "alpha").hits())
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("tag/multi.md");
      assertThat(searchTagged(service, "billing").hits())
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactlyInAnyOrder("tag/doc.md", "tag/multi.md");
      assertThat(searchTagged(service, "zeta").hits())
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("tag/multi.md");
    }
  }

  @Test
  @DisplayName("TC-Q08-02 tag 过滤只匹配 tags 数组，大小写与转义语义一致")
  void tagFilterRestrictsToTagsArrayAndEscapes() {
    CountingEmbedding embeddings = new CountingEmbedding(new MockEmbeddingProvider());
    QaKnowledgeServiceImpl service = service(embeddings);
    try (ProjectContextHolder.Scope ignored = open("tagprobe2")) {
      service.ingest(
          new QaDocumentIngestRequest(
              "schema/orders.sql",
              QaDocType.SQL_DDL,
              "1",
              List.of("billing"),
              "-- invoice schema\nCREATE TABLE orders (id INT PRIMARY KEY);"));

      // SQL DDL metadata 含 primaryKeys:["id"]，但 id 不是 tags 数组的元素。
      assertThat(searchTagged(service, "id").hits()).isEmpty();
      assertThat(searchTagged(service, "billing").hits())
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("schema/orders.sql");
      // SQLite LIKE 曾对 ASCII 大小写不敏感；现在两种方言都按精确值比较。
      assertThat(searchTagged(service, "BILLING").hits()).isEmpty();

      service.ingest(
          new QaDocumentIngestRequest(
              "tag/special.md",
              QaDocType.PRD_MARKDOWN,
              "1",
              List.of("line\nbreak", "tab\there", "ha%ha_"),
              "# Special\n\ninvoice widget gamma"));

      for (String tag : List.of("line\nbreak", "tab\there", "ha%ha_")) {
        assertThat(searchTagged(service, tag).hits())
            .extracting(QaKnowledgeHit::sourceKey)
            .contains("tag/special.md");
      }
      assertThat(searchTagged(service, "line").hits()).isEmpty();
    }
  }

  private static QaKnowledgeSearchResult searchTagged(QaKnowledgeServiceImpl service, String tag) {
    return service.search(new QaKnowledgeSearchRequest("invoice", null, null, tag, 5));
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

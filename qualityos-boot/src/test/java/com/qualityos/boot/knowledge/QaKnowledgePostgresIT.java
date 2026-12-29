package com.qualityos.boot.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.cli.QualityOsRuntime;
import com.qualityos.core.knowledge.ChunkStore.KeywordMatch;
import com.qualityos.core.knowledge.ChunkStore.VectorMatch;
import com.qualityos.core.knowledge.QaChunkFilter;
import com.qualityos.core.knowledge.QaDocType;
import com.qualityos.core.knowledge.QaDocumentIngestRequest;
import com.qualityos.core.knowledge.QaKnowledgeHit;
import com.qualityos.core.knowledge.QaKnowledgeSearchRequest;
import com.qualityos.core.knowledge.QaKnowledgeSearchResult;
import com.qualityos.core.project.ProjectContext;
import com.qualityos.core.project.ProjectContextHolder;
import com.qualityos.knowledge.EmbeddingProviderRegistry;
import com.qualityos.knowledge.MarkdownAwareChunker;
import com.qualityos.knowledge.MockEmbeddingProvider;
import com.qualityos.knowledge.QaKnowledgeProperties;
import com.qualityos.knowledge.QaKnowledgeServiceImpl;
import com.qualityos.knowledge.parser.QaDocumentChunkerRouter;
import com.qualityos.storage.knowledge.JdbcKnowledgeChunkStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * PRD-Q08：真实 PostgreSQL 16 下的 V29 迁移与混合检索过滤。
 *
 * <p>只在提供 {@code QUALITYOS_TEST_POSTGRES_URL} 时执行；使用独立库 {@code qualityos_qa_kb_it}，避免与其它 IT 共享 CI
 * 库时 互相污染。
 */
@EnabledIfEnvironmentVariable(named = "QUALITYOS_TEST_POSTGRES_URL", matches = ".+")
@SpringBootTest(classes = {QualityOsRuntime.class, QaKnowledgePostgresIT.EmbeddingOverride.class})
class QaKnowledgePostgresIT {

  private static final String ISOLATED_DATABASE = "qualityos_qa_kb_it";
  private static final Path WORKSPACE = tempDir("qualityos-qa-pg-");
  private static final String JDBC_URL = isolateDatabase();

  @DynamicPropertySource
  static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> JDBC_URL);
    registry.add(
        "spring.datasource.username",
        () -> System.getenv().getOrDefault("QUALITYOS_TEST_POSTGRES_USER", ""));
    registry.add(
        "spring.datasource.password",
        () -> System.getenv().getOrDefault("QUALITYOS_TEST_POSTGRES_PASSWORD", ""));
    registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
    registry.add("spring.datasource.hikari.data-source-properties", () -> Map.of());
    registry.add("workspace.root", WORKSPACE::toString);
    registry.add("qualityos.providers[0].name", () -> "mock");
    registry.add("qualityos.providers[0].type", () -> "mock");
    registry.add("qualityos.security.mode", () -> "enforced");
    registry.add("qualityos.knowledge.validate-bindings-on-startup", () -> "false");
    registry.add("qualityos.knowledge.build-wait-timeout", () -> "30s");
    registry.add("qualityos.embedding.enabled", () -> "true");
    registry.add("qualityos.embedding.default-provider", () -> "pg-embed");
    registry.add("qualityos.embedding.providers[pg-embed].type", () -> "mock");
    registry.add("qualityos.embedding.providers[pg-embed].model", () -> "pg-embedding");
    registry.add("qualityos.embedding.providers[pg-embed].dimension", () -> "8");
  }

  @TestConfiguration
  static class EmbeddingOverride {
    @Bean
    @Primary
    EmbeddingProviderRegistry qaPgEmbeddingProviderRegistry() {
      return new EmbeddingProviderRegistry(
          true,
          "pg-embed",
          Map.of("pg-embed", new MockEmbeddingProvider("pg-embed", "pg-embedding", 8)));
    }
  }

  @Autowired private JdbcKnowledgeChunkStore store;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("TC-Q08-07（PostgreSQL 16）：V29 生效，无过滤/单过滤/全过滤的 tsvector 与向量检索均可用")
  void postgresMigrationAndFilteredHybridSearch() {
    Integer applied =
        jdbc.queryForObject(
            "select count(*) from flyway_schema_history where version = '29' and success = true",
            Integer.class);
    assertThat(applied).as("Flyway 必须成功应用 V29").isEqualTo(1);

    MockEmbeddingProvider embeddings = new MockEmbeddingProvider("pg-embed", "pg-embedding", 8);
    QaKnowledgeServiceImpl service =
        new QaKnowledgeServiceImpl(
            store,
            embeddings,
            new QaKnowledgeProperties(1200, false, 50),
            new QaDocumentChunkerRouter(new MarkdownAwareChunker()));
    String project = "qapg" + System.nanoTime();
    String query = "UNIQUEPGTOKEN";
    try (ProjectContextHolder.Scope ignored =
        ProjectContextHolder.open(new ProjectContext(project, "local"))) {
      service.ingest(defect("pg/a.yaml", "1", List.of("pay", "hot"), "pay", query));
      service.ingest(
          new QaDocumentIngestRequest(
              "pg/b.md",
              QaDocType.PRD_MARKDOWN,
              "2",
              List.of("billing"),
              "# Billing\n\n" + query + " invoice flow"));
      service.ingest(defect("pg/c.yaml", "v1", List.of("other"), "pay", query));

      String kbId = store.qaKnowledgeBaseId(project);
      Integer tsMatches =
          jdbc.queryForObject(
              "select count(*) from knowledge_chunks where kb_id = ? "
                  + "and search_vector @@ plainto_tsquery('simple', ?)",
              Integer.class,
              kbId,
              query);
      assertThat(tsMatches).as("PostgreSQL tsvector 已写入并可匹配").isEqualTo(3);

      List<KeywordMatch> noFilter =
          store.keywordSearch(kbId, query, 10, new QaChunkFilter(project, null, null, null));
      assertThat(noFilter).hasSize(3);
      assertThat(noFilter).allMatch(match -> match.rawScore() > 0 && match.rawScore() != 1.0d);

      assertThat(
              store.keywordSearch(
                  kbId, query, 10, new QaChunkFilter(project, "DEFECT_HISTORY", null, null)))
          .hasSize(2);
      assertThat(store.keywordSearch(kbId, query, 10, new QaChunkFilter(project, null, "2", null)))
          .hasSize(1);
      assertThat(
              store.keywordSearch(kbId, query, 10, new QaChunkFilter(project, null, null, "pay")))
          .hasSize(1);
      assertThat(
              store.keywordSearch(
                  kbId, query, 10, new QaChunkFilter(project, "DEFECT_HISTORY", "1", "hot")))
          .hasSize(1);
      assertThat(
              store.keywordSearch(
                  kbId, query, 10, new QaChunkFilter(project, null, null, "module")))
          .isEmpty();

      List<VectorMatch> vectors =
          store.vectorSearch(
              kbId,
              embeddings.embed(query),
              10,
              new QaChunkFilter(project, "DEFECT_HISTORY", null, null));
      assertThat(vectors).hasSize(2);
      assertThat(vectors).allMatch(match -> !match.chunk().content().contains("invoice flow"));
      assertThat(vectors).extracting(match -> match.chunk().id()).doesNotHaveDuplicates();
      assertThat(
              store.vectorSearch(
                  kbId, embeddings.embed(query), 10, new QaChunkFilter(project, null, null, "hot")))
          .hasSize(1);

      QaKnowledgeSearchResult unfiltered =
          service.search(new QaKnowledgeSearchRequest(query, null, null, null, 10));
      assertThat(unfiltered.degradedMode()).isEqualTo(QaKnowledgeSearchResult.NONE);
      assertThat(unfiltered.hits()).hasSize(3);

      QaKnowledgeSearchResult filtered =
          service.search(new QaKnowledgeSearchRequest(query, null, "1", "hot", 10));
      assertThat(filtered.degradedMode()).isEqualTo(QaKnowledgeSearchResult.NONE);
      assertThat(filtered.hits())
          .extracting(QaKnowledgeHit::sourceKey)
          .containsExactly("pg/a.yaml");

      QaKnowledgeSearchResult tagged =
          service.search(new QaKnowledgeSearchRequest(query, null, null, "pay", 10));
      assertThat(tagged.hits()).extracting(QaKnowledgeHit::sourceKey).containsExactly("pg/a.yaml");
    }
  }

  private static QaDocumentIngestRequest defect(
      String key, String version, List<String> tags, String module, String token) {
    return new QaDocumentIngestRequest(
        key,
        QaDocType.DEFECT_HISTORY,
        version,
        tags,
        """
        - defectId: D-pg
          severity: HIGH
          module: %s
          fixCommit: abc
          detail: %s defect
        """
            .formatted(module, token));
  }

  private static Path tempDir(String prefix) {
    try {
      Path path = Files.createTempDirectory(prefix);
      path.toFile().deleteOnExit();
      return path.toRealPath();
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  private static String isolateDatabase() {
    String baseUrl = System.getenv("QUALITYOS_TEST_POSTGRES_URL");
    if (baseUrl == null || baseUrl.isBlank()) {
      return "";
    }
    ensureDatabaseExists(baseUrl, ISOLATED_DATABASE);
    return replaceDatabaseName(baseUrl, ISOLATED_DATABASE);
  }

  private static String replaceDatabaseName(String jdbcUrl, String database) {
    int scheme = jdbcUrl.indexOf("://");
    int slash = scheme < 0 ? -1 : jdbcUrl.indexOf('/', scheme + 3);
    if (slash < 0) {
      throw new IllegalArgumentException("PostgreSQL JDBC URL 缺少数据库名");
    }
    int query = jdbcUrl.indexOf('?', slash);
    String suffix = query < 0 ? "" : jdbcUrl.substring(query);
    return jdbcUrl.substring(0, slash + 1) + database + suffix;
  }

  private static void ensureDatabaseExists(String adminUrl, String database) {
    String user = System.getenv().getOrDefault("QUALITYOS_TEST_POSTGRES_USER", "");
    String password = System.getenv().getOrDefault("QUALITYOS_TEST_POSTGRES_PASSWORD", "");
    try (Connection connection = DriverManager.getConnection(adminUrl, user, password);
        Statement statement = connection.createStatement()) {
      try (ResultSet existing =
          statement.executeQuery("select 1 from pg_database where datname = '" + database + "'")) {
        if (existing.next()) {
          return;
        }
      }
      statement.execute("create database " + database);
    } catch (SQLException error) {
      throw new IllegalStateException("无法为 QaKnowledgePostgresIT 创建隔离库 " + database, error);
    }
  }
}

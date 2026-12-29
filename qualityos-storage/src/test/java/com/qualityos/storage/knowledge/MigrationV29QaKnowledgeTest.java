package com.qualityos.storage.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** PRD-Q08：V29 回填默认值、部分 sha256 唯一，以及 (project_id, source_key) 唯一。 */
class MigrationV29QaKnowledgeTest {

  private static final String V23 = "23";

  @TempDir Path tempDir;

  @Test
  @DisplayName("V23 存量行升级后带上 default / GENERIC / 1 / {}")
  void backfillDefaultsFromV23() throws Exception {
    Path db = tempDir.resolve("v29-backfill.db");
    String url = "jdbc:sqlite:" + db.toAbsolutePath();
    migrate(url, V23);
    try (Connection connection = DriverManager.getConnection(url);
        Statement statement = connection.createStatement()) {
      statement.execute(
          "INSERT INTO knowledge_bases (id, name, chunk_size, chunk_overlap, status, created_at, updated_at) "
              + "VALUES ('kb_old', 'old', 800, 120, 'READY', 1, 1)");
      statement.execute(
          "INSERT INTO knowledge_documents (id, kb_id, path, title, content_type, sha256, size_bytes, status, created_at, updated_at) "
              + "VALUES ('doc_old', 'kb_old', 'a.md', 'a', 'text/markdown', 'abc', 1, 'INDEXED', 1, 1)");
      statement.execute(
          "INSERT INTO knowledge_chunks (id, kb_id, generation_id, doc_id, doc_path, title, heading_path, "
              + "chunk_index, start_line, end_line, content, token_estimate, content_sha256) "
              + "VALUES ('chk_old', 'kb_old', 'kgen_old', 'doc_old', 'a.md', 'a', '', 0, 1, 1, 'body', 1, 'abc')");
    }
    migrate(url, null);
    JdbcTemplate jdbc = jdbc(url);
    assertThat(
            jdbc.queryForObject(
                "select project_id from knowledge_bases where id = 'kb_old'", String.class))
        .isEqualTo("default");
    assertThat(
            jdbc.queryForObject(
                "select env from knowledge_bases where id = 'kb_old'", String.class))
        .isEqualTo("local");
    assertThat(
            jdbc.queryForObject(
                "select doc_type from knowledge_documents where id = 'doc_old'", String.class))
        .isEqualTo("GENERIC");
    assertThat(
            jdbc.queryForObject(
                "select version from knowledge_documents where id = 'doc_old'", String.class))
        .isEqualTo("1");
    assertThat(
            jdbc.queryForObject(
                "select metadata_json from knowledge_documents where id = 'doc_old'", String.class))
        .isEqualTo("{}");
    assertThat(
            jdbc.queryForObject(
                "select tags_json from knowledge_documents where id = 'doc_old'", String.class))
        .isEqualTo("[]");
    assertThat(
            jdbc.queryForObject(
                "select tags_json from knowledge_chunks where id = 'chk_old'", String.class))
        .isEqualTo("[]");
    assertThat(
            jdbc.queryForObject(
                "select project_id from knowledge_chunks where id = 'chk_old'", String.class))
        .isEqualTo("default");
  }

  @Test
  @DisplayName("相同 sha 在有 source_key 时可以共存，空 source_key 与相同 source_key 仍然唯一")
  void partialUniqueAndSourceKey() {
    Path db = tempDir.resolve("v29-unique.db");
    String url = "jdbc:sqlite:" + db.toAbsolutePath();
    migrate(url, null);
    JdbcTemplate jdbc = jdbc(url);
    insertBase(jdbc, "kb_qa");
    insertDoc(jdbc, "d1", "kb_qa", "same-sha", "order", "rules-a.md");
    insertDoc(jdbc, "d2", "kb_qa", "same-sha", "order", "rules-b.md");
    assertThat(jdbc.queryForObject("select count(*) from knowledge_documents", Integer.class))
        .isEqualTo(2);
    insertDoc(jdbc, "d3", "kb_qa", "same-sha", "order", null);
    assertThatThrownBy(() -> insertDoc(jdbc, "d3b", "kb_qa", "same-sha", "order", null))
        .isInstanceOf(DataAccessException.class);
    insertDoc(jdbc, "d4", "kb_qa", "other-sha", "order", null);
    assertThatThrownBy(() -> insertDoc(jdbc, "d5", "kb_qa", "other-sha", "order", null))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> insertDoc(jdbc, "d6", "kb_qa", "third-sha", "order", "rules-a.md"))
        .isInstanceOf(DataAccessException.class);
    List<String> indexes =
        jdbc.queryForList("select name from sqlite_master where type = 'index'", String.class);
    assertThat(indexes)
        .contains(
            "uk_knowledge_documents_kb_sha256",
            "uk_knowledge_docs_project_source_key",
            "idx_knowledge_chunks_project_doctype",
            "idx_knowledge_bases_project");
  }

  @Test
  @DisplayName("PostgreSQL V29 是部分唯一索引，tags_json 独立成列，env 与项目标识同宽")
  void postgresqlScriptMatchesContract() throws Exception {
    String sql =
        Files.readString(
            Path.of("src/main/resources/db/migration/postgresql/V29__qa_knowledge_domain_rag.sql"));
    assertThat(sql)
        .contains("ADD COLUMN IF NOT EXISTS project_id VARCHAR(64) NOT NULL DEFAULT 'default'");
    assertThat(sql).contains("ADD COLUMN IF NOT EXISTS env VARCHAR(64) NOT NULL DEFAULT 'local'");
    assertThat(sql).contains("ADD COLUMN IF NOT EXISTS tags_json TEXT NOT NULL DEFAULT '[]'");
    assertThat(sql).contains("WHERE source_key IS NULL");
    assertThat(sql).contains("WHERE source_key IS NOT NULL");
    assertThat(sql).contains("idx_knowledge_chunks_project_doctype");
    assertThat(sql).doesNotContain("BIGINT");
  }

  private static void migrate(String url, String target) {
    var configured =
        Flyway.configure().dataSource(url, "", "").locations("classpath:db/migration/sqlite");
    if (target != null) {
      configured.target(target);
    }
    configured.load().migrate();
  }

  private static JdbcTemplate jdbc(String url) {
    return new JdbcTemplate(new DriverManagerDataSource(url));
  }

  private static void insertBase(JdbcTemplate jdbc, String id) {
    jdbc.update(
        "INSERT INTO knowledge_bases (id, name, chunk_size, chunk_overlap, status, created_at, updated_at, project_id, env) "
            + "VALUES (?, ?, 800, 120, 'READY', 1, 1, 'order', 'local')",
        id,
        id);
  }

  private static void insertDoc(
      JdbcTemplate jdbc, String id, String kbId, String sha, String projectId, String sourceKey) {
    jdbc.update(
        "INSERT INTO knowledge_documents (id, kb_id, path, title, content_type, sha256, size_bytes, status, "
            + "created_at, updated_at, project_id, doc_type, source_key, version, metadata_json) "
            + "VALUES (?, ?, 'p', 't', 'text/plain', ?, 1, 'INDEXED', 1, 1, ?, 'GENERIC', ?, '1', '{}')",
        id,
        kbId,
        sha,
        projectId,
        sourceKey);
  }
}

package com.qualityos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V31 评测表：SQLite 能建表并守住版本唯一，PostgreSQL 时间列是 TIMESTAMPTZ。 */
class MigrationV31EvalFrameworkTest {

  @TempDir Path tempDir;

  @Test
  @DisplayName("SQLite 迁到 V31 后有四张评测表和约定索引")
  void sqliteCreatesEvalTables() {
    Path db = tempDir.resolve("v31.db");
    String url = "jdbc:sqlite:" + db.toAbsolutePath();
    migrate(url);
    JdbcTemplate jdbc = jdbc(url);
    List<String> tables =
        jdbc.queryForList(
            "select name from sqlite_master where type = 'table' order by name", String.class);
    assertThat(tables).contains("eval_datasets", "eval_cases", "eval_runs", "eval_case_results");
    List<String> indexes =
        jdbc.queryForList("select name from sqlite_master where type = 'index'", String.class);
    assertThat(indexes)
        .contains(
            "uk_eval_datasets_project_name_ver",
            "uk_eval_cases_dataset_key",
            "idx_eval_runs_dataset",
            "idx_eval_case_results_run");
  }

  @Test
  @DisplayName("同一项目下的评测集名称和版本不能插两次")
  void projectNameVersionIsUnique() {
    Path db = tempDir.resolve("v31-unique.db");
    String url = "jdbc:sqlite:" + db.toAbsolutePath();
    migrate(url);
    JdbcTemplate jdbc = jdbc(url);
    insertDataset(jdbc, "eds1");
    assertThatThrownBy(() -> insertDataset(jdbc, "eds2")).isInstanceOf(DataAccessException.class);
  }

  @Test
  @DisplayName("PostgreSQL V31 的时刻列是 TIMESTAMPTZ，耗时才是 BIGINT")
  void postgresqlInstantsAreTimestamptz() throws Exception {
    String sql =
        Files.readString(
            Path.of("src/main/resources/db/migration/postgresql/V31__qa_eval_and_mcp_kit.sql"));
    int instantColumns = 0;
    for (String line : sql.split("\n")) {
      String trimmed = line.strip();
      if (isInstantColumn(trimmed)) {
        instantColumns = instantColumns + 1;
        assertThat(trimmed).contains("TIMESTAMPTZ");
        assertThat(trimmed).doesNotContain("BIGINT");
      }
    }
    assertThat(instantColumns).isEqualTo(3);
    assertThat(sql).contains("duration_ms");
    assertThat(sql).contains("max_latency_ms");
    assertThat(sql).contains("BIGINT");
    assertThat(sql).doesNotContain("created_at    BIGINT");
    assertThat(sql).contains("uk_eval_datasets_project_name_ver");
  }

  private static boolean isInstantColumn(String trimmed) {
    return trimmed.startsWith("created_at")
        || trimmed.startsWith("started_at")
        || trimmed.startsWith("finished_at");
  }

  private static void migrate(String url) {
    Flyway.configure()
        .dataSource(url, "", "")
        .locations("classpath:db/migration/sqlite")
        .load()
        .migrate();
  }

  private static JdbcTemplate jdbc(String url) {
    return new JdbcTemplate(new DriverManagerDataSource(url));
  }

  private static void insertDataset(JdbcTemplate jdbc, String id) {
    jdbc.update(
        "INSERT INTO eval_datasets"
            + " (dataset_id, project_id, name, version, task_type, created_at)"
            + " VALUES (?, 'order', 'golden', '1.0', 'TEST_CASE_GEN', 1)",
        id);
  }
}

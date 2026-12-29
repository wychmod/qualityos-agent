package com.qualityos.storage.workflow;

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

/** V30 工作流表：SQLite 能建表并守住版本唯一，PostgreSQL 时间列是 TIMESTAMPTZ。 */
class MigrationV30WorkflowsTest {

  @TempDir Path tempDir;

  @Test
  @DisplayName("SQLite 迁到 V30 后有三张表和约定索引")
  void sqliteCreatesWorkflowTables() {
    Path db = tempDir.resolve("v30.db");
    String url = "jdbc:sqlite:" + db.toAbsolutePath();
    migrate(url);
    JdbcTemplate jdbc = jdbc(url);
    List<String> tables =
        jdbc.queryForList(
            "select name from sqlite_master where type = 'table' order by name", String.class);
    assertThat(tables)
        .contains("workflow_definitions", "workflow_runs", "workflow_node_executions");
    List<String> indexes =
        jdbc.queryForList("select name from sqlite_master where type = 'index'", String.class);
    assertThat(indexes)
        .contains(
            "uk_workflow_definitions_project_name_ver",
            "idx_workflow_runs_project_env",
            "idx_workflow_runs_trace",
            "uk_workflow_nodes_run_node_attempt");
  }

  @Test
  @DisplayName("同一项目下的名称和版本不能插两次")
  void projectNameVersionIsUnique() {
    Path db = tempDir.resolve("v30-unique.db");
    String url = "jdbc:sqlite:" + db.toAbsolutePath();
    migrate(url);
    JdbcTemplate jdbc = jdbc(url);
    insertDefinition(jdbc, "wfd1");
    assertThatThrownBy(() -> insertDefinition(jdbc, "wfd2"))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  @DisplayName("PostgreSQL V30 的时刻列是 TIMESTAMPTZ，耗时才是 BIGINT")
  void postgresqlInstantsAreTimestamptz() throws Exception {
    String sql =
        Files.readString(
            Path.of("src/main/resources/db/migration/postgresql/V30__qa_workflows.sql"));
    int instantColumns = 0;
    for (String line : sql.split("\n")) {
      String trimmed = line.strip();
      if (isInstantColumn(trimmed)) {
        instantColumns = instantColumns + 1;
        assertThat(trimmed).contains("TIMESTAMPTZ");
        assertThat(trimmed).doesNotContain("BIGINT");
      }
    }
    assertThat(instantColumns).isEqualTo(6);
    assertThat(sql).contains("duration_ms");
    assertThat(sql).contains("BIGINT");
    assertThat(sql).contains("uk_workflow_definitions_project_name_ver");
  }

  private static boolean isInstantColumn(String trimmed) {
    return trimmed.startsWith("created_at")
        || trimmed.startsWith("updated_at")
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

  private static void insertDefinition(JdbcTemplate jdbc, String id) {
    jdbc.update(
        "INSERT INTO workflow_definitions"
            + " (id, project_id, name, version, definition_yaml, builtin, created_at, updated_at)"
            + " VALUES (?, 'order', 'Auto-Heal', 1, 'name: Auto-Heal', 0, 1, 1)",
        id);
  }
}

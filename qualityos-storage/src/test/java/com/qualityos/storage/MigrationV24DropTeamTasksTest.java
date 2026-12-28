package com.qualityos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.task.SessionTodoItem;
import com.qualityos.core.task.SessionTodoStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** TC-Q01-01：验证 Flyway V1–V24 迁移后三张 team_task 表已移除，且 session_todos、知识库及核心运行/审计表完整可用。 */
@SpringBootTest(classes = StorageTestApplication.class)
class MigrationV24DropTeamTasksTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDb();

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  @Autowired private DataSource dataSource;
  @Autowired private SessionTodoStore sessionTodoStore;

  @Test
  @DisplayName("TC-Q01-01：V24 移除 team_tasks 三表并完整保留 session_todos、知识库与核心表")
  void v24DropsTeamTaskTablesAndKeepsCoreTables() throws Exception {
    Set<String> tables = new HashSet<>();
    try (Connection conn = dataSource.getConnection();
        Statement stmt = conn.createStatement();
        ResultSet rs = stmt.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'")) {
      while (rs.next()) {
        tables.add(rs.getString(1));
      }
    }

    assertThat(tables)
        .doesNotContain("team_tasks", "team_task_dependencies", "team_task_audit")
        .contains(
            "session_todos",
            "runs",
            "llm_calls",
            "tool_invocations",
            "sessions",
            "temporary_artifacts",
            "run_checkpoints");

    sessionTodoStore.replace(
        "cli:u1:qa", List.of(new SessionTodoItem("执行 V24 回归", "in_progress", "正在执行 V24 回归")));
    assertThat(sessionTodoStore.get("cli:u1:qa"))
        .singleElement()
        .extracting(SessionTodoItem::content)
        .isEqualTo("执行 V24 回归");
  }

  private static String tempDb() {
    try {
      Path file = Files.createTempFile("qualityos-v24-test-", ".db");
      file.toFile().deleteOnExit();
      return file.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

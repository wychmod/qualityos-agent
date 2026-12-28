package com.qualityos.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.sandbox.WhitelistType;
import com.qualityos.storage.sandbox.JpaSandboxWhitelistStore;
import com.qualityos.storage.sandbox.SandboxWhitelistEntryRepository;
import com.qualityos.storage.sandbox.SandboxWhitelistSeedRepository;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * PRD-Q02：验证 Flyway V25 双轨迁移——6 张表新增 project_id/env、存量 V24 行升级回填、同作用域唯一/跨作用域共存、6 个复合索引存在， 以及
 * PostgreSQL V25 脚本同构。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class MigrationV25ProjectIsolationTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDb("qualityos-v25-test-");

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
  }

  @Autowired private DataSource dataSource;
  @Autowired private SandboxWhitelistEntryRepository whitelistRepo;
  @Autowired private SandboxWhitelistSeedRepository seedRepo;

  @Test
  @DisplayName("V25：6 张表含隔离列与复合索引，跨作用域可共存、同作用域唯一约束拦截，JpaSandboxWhitelistStore 查重不崩")
  void v25AddsColumnsIndexesAndScopedUniqueness() throws Exception {
    for (String table :
        new String[] {
          "sessions",
          "runs",
          "llm_calls",
          "tool_invocations",
          "sandbox_whitelist_entries",
          "mcp_server_configs"
        }) {
      assertThat(columnsOf(dataSource, table))
          .as("表 %s 应包含 project_id 和 env", table)
          .contains("project_id", "env");
      assertThat(indexesOf(dataSource, table))
          .as("表 %s 应包含按 project_id/env 建的索引", table)
          .anyMatch(idx -> idx.contains("project_env"));
    }

    try (Connection conn = dataSource.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.executeUpdate(
          "INSERT INTO sandbox_whitelist_entries (type, value, description, created_at, updated_at, project_id, env) "
              + "VALUES ('HTTP_DOMAIN', 'api.internal', 'order fat', 1000, 1000, 'order', 'fat')");
      stmt.executeUpdate(
          "INSERT INTO sandbox_whitelist_entries (type, value, description, created_at, updated_at, project_id, env) "
              + "VALUES ('HTTP_DOMAIN', 'api.internal', 'order uat', 1000, 1000, 'order', 'uat')");
      // 同作用域重复插入必须触发唯一约束失败
      assertThatThrownBy(
              () ->
                  stmt.executeUpdate(
                      "INSERT INTO sandbox_whitelist_entries (type, value, description, created_at, updated_at, project_id, env) "
                          + "VALUES ('HTTP_DOMAIN', 'api.internal', 'dup', 1000, 1000, 'order', 'fat')"))
          .isInstanceOf(SQLException.class);
    }

    // 多个作用域共存同一 (type, value) 后，JpaSandboxWhitelistStore 查重与全局基线不抛非唯一异常
    JpaSandboxWhitelistStore store = new JpaSandboxWhitelistStore(whitelistRepo, seedRepo);
    assertThat(store.findByTypeAndValue(WhitelistType.HTTP_DOMAIN, "api.internal")).isEmpty();
    assertThat(
            store.findByScopeAndTypeAndValue(
                "order", "fat", WhitelistType.HTTP_DOMAIN, "api.internal"))
        .isPresent();
    assertThat(store.countByScopeAndType("order", "fat", WhitelistType.HTTP_DOMAIN)).isEqualTo(1L);
  }

  @Test
  @DisplayName("V24 -> V25 存量升级：业务表历史行回填 default/local，规则/MCP 历史行回填 */*")
  void v24ToV25UpgradeBackfillsExistingRows() throws Exception {
    String upgradeUrl = "jdbc:sqlite:" + tempDb("qualityos-v24-to-v25-");
    DriverManagerDataSource ds = new DriverManagerDataSource(upgradeUrl);

    // 1. 先迁到 V24，往 6 张表写入存量旧行
    Flyway.configure()
        .dataSource(ds)
        .locations("classpath:db/migration/sqlite")
        .target("24")
        .load()
        .migrate();

    try (Connection conn = ds.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.executeUpdate(
          "INSERT INTO sessions (session_id, profile_name, channel, user_id, messages_json, status, created_at, last_active_at) "
              + "VALUES ('legacy-s1', 'smoke', 'cli', 'u1', '[]', 'active', 1000, 1000)");
      stmt.executeUpdate(
          "INSERT INTO runs (run_id, session_id, profile_name, entry_point, mode, status, "
              + "partial_output_incomplete, last_seq, accepted_at, deadline_at, updated_at) "
              + "VALUES ('legacy-r1', 'legacy-s1', 'smoke', 'cli', 'NORMAL', 'COMPLETED', 0, 1, 1000, 2000, 1000)");
      stmt.executeUpdate(
          "INSERT INTO llm_calls (session_id, provider, model, success, duration_ms, created_at) "
              + "VALUES ('legacy-s1', 'mock', 'mock-m', 1, 10, 1000)");
      stmt.executeUpdate(
          "INSERT INTO tool_invocations (session_id, tool_name, success, duration_ms, created_at) "
              + "VALUES ('legacy-s1', 'read_file', 1, 5, 1000)");
      stmt.executeUpdate(
          "INSERT INTO sandbox_whitelist_entries (type, value, description, created_at, updated_at) "
              + "VALUES ('HTTP_DOMAIN', 'legacy.example.com', 'legacy', 1000, 1000)");
      stmt.executeUpdate(
          "INSERT INTO mcp_server_configs (name, transport, enabled, command, env_json, "
              + "auth_header_name, auth_scheme, connect_timeout_ms, read_timeout_ms, created_by, created_at, updated_at) "
              + "VALUES ('legacy-mcp', 'stdio', 1, 'echo hi', '{}', 'Authorization', 'Bearer', 10000, 30000, 'admin', 1000, 1000)");
    }

    // 2. 升级到 V25，验证存量回填值
    Flyway.configure()
        .dataSource(ds)
        .locations("classpath:db/migration/sqlite")
        .target("25")
        .load()
        .migrate();

    try (Connection conn = ds.getConnection();
        Statement stmt = conn.createStatement()) {
      assertBackfill(stmt, "sessions", "session_id = 'legacy-s1'", "default", "local");
      assertBackfill(stmt, "runs", "run_id = 'legacy-r1'", "default", "local");
      assertBackfill(stmt, "llm_calls", "session_id = 'legacy-s1'", "default", "local");
      assertBackfill(stmt, "tool_invocations", "session_id = 'legacy-s1'", "default", "local");
      assertBackfill(stmt, "sandbox_whitelist_entries", "value = 'legacy.example.com'", "*", "*");
      assertBackfill(stmt, "mcp_server_configs", "name = 'legacy-mcp'", "*", "*");
    }
  }

  @Test
  @DisplayName("PostgreSQL V25 脚本与 SQLite 语义同构（含全部 6 表、作用域唯一索引与复合索引）")
  void postgresqlV25SqlParity() throws Exception {
    try (InputStream in =
        MigrationV25ProjectIsolationTest.class.getResourceAsStream(
            "/db/migration/postgresql/V25__project_env_isolation.sql")) {
      assertThat(in).isNotNull();
      String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      assertThat(sql)
          .contains("ALTER TABLE sessions")
          .contains("ALTER TABLE runs")
          .contains("ALTER TABLE llm_calls")
          .contains("ALTER TABLE tool_invocations")
          .contains("ALTER TABLE sandbox_whitelist_entries")
          .contains("ALTER TABLE mcp_server_configs")
          .contains("ux_sandbox_whitelist_scope_type_value")
          .contains("idx_sessions_project_env")
          .contains("idx_runs_project_env")
          .contains("idx_llm_calls_project_env")
          .contains("idx_tool_invocations_project_env");
    }
  }

  private static void assertBackfill(
      Statement stmt, String table, String where, String expectedProject, String expectedEnv)
      throws Exception {
    try (ResultSet rs =
        stmt.executeQuery("SELECT project_id, env FROM " + table + " WHERE " + where)) {
      assertThat(rs.next()).as("表 %s 存量行应存在", table).isTrue();
      assertThat(rs.getString("project_id")).isEqualTo(expectedProject);
      assertThat(rs.getString("env")).isEqualTo(expectedEnv);
    }
  }

  private static Set<String> columnsOf(DataSource ds, String table) throws Exception {
    Set<String> columns = new HashSet<>();
    try (Connection conn = ds.getConnection();
        Statement stmt = conn.createStatement();
        ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
      while (rs.next()) {
        columns.add(rs.getString("name"));
      }
    }
    return columns;
  }

  private static Set<String> indexesOf(DataSource ds, String table) throws Exception {
    Set<String> indexes = new HashSet<>();
    try (Connection conn = ds.getConnection();
        Statement stmt = conn.createStatement();
        ResultSet rs = stmt.executeQuery("PRAGMA index_list(" + table + ")")) {
      while (rs.next()) {
        indexes.add(rs.getString("name"));
      }
    }
    return indexes;
  }

  private static String tempDb(String prefix) {
    try {
      Path file = Files.createTempFile(prefix, ".db");
      file.toFile().deleteOnExit();
      return file.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

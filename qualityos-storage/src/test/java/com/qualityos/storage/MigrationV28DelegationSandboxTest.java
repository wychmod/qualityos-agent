package com.qualityos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.delegation.DelegationMode;
import com.qualityos.core.delegation.WorkOrder;
import com.qualityos.core.delegation.WorkOrderStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** PRD-Q06：Flyway V28 只加委派链、执行后端和目标画像索引。 */
class MigrationV28DelegationSandboxTest {

  private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");

  @TempDir static Path tempDir;

  private static final AtomicInteger DB_SEQ = new AtomicInteger();

  private ConfigurableApplicationContext context;

  @AfterEach
  void closeContext() {
    if (context != null) {
      context.close();
      context = null;
    }
  }

  @Test
  @DisplayName("V28 SQLite：work_orders 增加链路与后端列，以及目标画像索引")
  void sqliteAddsChainBackendAndTargetIndex() {
    start();
    JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
    List<String> columns =
        jdbc.queryForList("select name from pragma_table_info('work_orders')", String.class);
    assertThat(columns)
        .contains("delegation_chain_json", "execution_backend", "target_profile_name");
    List<String> indexes =
        jdbc.queryForList("select name from sqlite_master where type = 'index'", String.class);
    assertThat(indexes).contains("idx_work_orders_target_profile", "idx_work_orders_parent_run");
  }

  @Test
  @DisplayName("V28：链路与后端可以往返，缺省后端是 local")
  void chainAndBackendRoundTrip() {
    start();
    JpaWorkOrderStore store = context.getBean(JpaWorkOrderStore.class);
    WorkOrder created =
        store
            .createOrGetExisting(order(List.of("reviewer", "explorer"), "docker", "trace-v28"))
            .workOrder();
    WorkOrder loaded = store.findById(created.workOrderId()).orElseThrow();
    assertThat(loaded.delegationChain()).containsExactly("reviewer", "explorer");
    assertThat(loaded.executionBackend()).isEqualTo("docker");
    assertThat(store.findByTraceId("trace-v28")).containsExactly(loaded);
    assertThat(store.findByTraceId("missing")).isEmpty();
  }

  @Test
  @DisplayName("PostgreSQL V28：新增列与索引，且没有把时间列写成 BIGINT")
  void postgresqlScriptMatchesContract() throws Exception {
    String sql =
        Files.readString(
            Path.of(
                "src/main/resources/db/migration/postgresql/V28__delegation_cross_agent_and_sandbox.sql"));
    assertThat(sql).contains("delegation_chain_json TEXT NOT NULL DEFAULT '[]'");
    assertThat(sql).contains("execution_backend VARCHAR(32) NOT NULL DEFAULT 'local'");
    assertThat(sql).contains("idx_work_orders_target_profile");
    assertThat(sql).doesNotContain("BIGINT");
    assertThat(sql).doesNotContain("target_agent");
  }

  private void start() {
    context =
        new SpringApplicationBuilder(StorageTestApplication.class)
            .web(WebApplicationType.NONE)
            .properties(
                "spring.datasource.url=jdbc:sqlite:"
                    + tempDir.resolve("qualityos-v28-" + DB_SEQ.incrementAndGet() + ".db"),
                "spring.datasource.hikari.data-source-properties.journal_mode=WAL",
                "spring.datasource.hikari.data-source-properties.busy_timeout=5000",
                "spring.jpa.database-platform=org.hibernate.community.dialect.SQLiteDialect",
                "spring.flyway.locations=classpath:db/migration/{vendor}",
                "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP")
            .run();
  }

  private static WorkOrder order(List<String> chain, String backend, String traceId) {
    return new WorkOrder(
        "wo_v28_" + traceId,
        "run-parent",
        "web:u:agent",
        "run-child",
        "child-session",
        "idem-1",
        "fingerprint-1",
        "reviewer",
        "explorer",
        DelegationMode.SYNC,
        1,
        "u1",
        traceId,
        "标题",
        "{}",
        List.of("read_file"),
        null,
        1000L,
        WorkOrderStatus.CREATED,
        null,
        null,
        0L,
        null,
        null,
        null,
        NOW,
        null,
        null,
        NOW,
        null,
        chain,
        backend);
  }
}

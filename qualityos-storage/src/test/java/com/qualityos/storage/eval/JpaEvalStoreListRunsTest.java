package com.qualityos.storage.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalGateStatus;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalTaskType;
import com.qualityos.storage.StorageTestApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 验证 {@link JpaEvalStore#listRuns} 在真实 SQLite/JPA 下的项目环境隔离、时间倒序、数据集过滤与条数限制。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaEvalStoreListRunsTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath() + "?foreign_keys=on";
  private static final Instant BASE = Instant.parse("2027-01-02T00:00:00Z");

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add("spring.datasource.hikari.data-source-properties.journal_mode", () -> "WAL");
    registry.add("spring.datasource.hikari.data-source-properties.busy_timeout", () -> "5000");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("qualityos-eval-list-runs-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaEvalStore store;

  @Test
  @DisplayName("listRuns 按项目与环境隔离、按 startedAt 倒序排列，并支持 datasetId 过滤与 limit 截断")
  void listRunsIsolatesScopeOrdersDescAndFiltersByDatasetAndLimit() {
    store.saveDataset(dataset("eds-a", "demo", "login"), List.of(evalCase("ecs-a", "eds-a", "c1")));
    store.saveDataset(dataset("eds-b", "demo", "order"), List.of(evalCase("ecs-b", "eds-b", "c2")));
    store.saveDataset(
        dataset("eds-other", "payments", "pay"), List.of(evalCase("ecs-o", "eds-other", "c3")));

    store.saveRun(evalRun("evr-old", "eds-a", "demo", "fat", BASE.plusSeconds(10)), List.of());
    store.saveRun(evalRun("evr-mid", "eds-b", "demo", "fat", BASE.plusSeconds(20)), List.of());
    store.saveRun(evalRun("evr-new", "eds-a", "demo", "fat", BASE.plusSeconds(30)), List.of());
    store.saveRun(evalRun("evr-prod", "eds-a", "demo", "prod", BASE.plusSeconds(40)), List.of());
    store.saveRun(
        evalRun("evr-other-proj", "eds-other", "payments", "fat", BASE.plusSeconds(50)), List.of());

    List<EvalRun> allDemoFat = store.listRuns("demo", "fat", null, 50);
    assertThat(allDemoFat)
        .extracting(EvalRun::evalRunId)
        .containsExactly("evr-new", "evr-mid", "evr-old");

    List<EvalRun> filteredByDataset = store.listRuns("demo", "fat", "eds-a", 50);
    assertThat(filteredByDataset)
        .extracting(EvalRun::evalRunId)
        .containsExactly("evr-new", "evr-old");

    List<EvalRun> limited = store.listRuns("demo", "fat", null, 2);
    assertThat(limited).extracting(EvalRun::evalRunId).containsExactly("evr-new", "evr-mid");

    List<EvalRun> paymentsFat = store.listRuns("payments", "fat", "", 10);
    assertThat(paymentsFat).extracting(EvalRun::evalRunId).containsExactly("evr-other-proj");
  }

  private static EvalDataset dataset(String id, String projectId, String name) {
    return new EvalDataset(id, projectId, name, "1.0", EvalTaskType.TEST_CASE_GEN, "desc", BASE);
  }

  private static EvalCase evalCase(String caseId, String datasetId, String key) {
    return new EvalCase(
        caseId, datasetId, key, "prompt", null, null, List.of(), List.of(), List.of(), null, null,
        null);
  }

  private static EvalRun evalRun(
      String runId, String datasetId, String projectId, String env, Instant startedAt) {
    return new EvalRun(
        runId,
        datasetId,
        projectId,
        env,
        "AGENT",
        "qa-author",
        null,
        EvalGateStatus.GATE_PASSED,
        List.of(),
        1,
        1,
        1.0,
        0.9,
        100.0,
        0,
        startedAt,
        startedAt.plusSeconds(5));
  }
}

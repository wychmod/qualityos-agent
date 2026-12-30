package com.qualityos.storage.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseResult;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** D5/D6：JpaEvalStore 往返、不可变重导入保护与跨数据集 caseId 改写保护。 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaEvalStoreTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath();
  private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");

  @DynamicPropertySource
  static void overrideDatasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> DB_URL);
    registry.add(
        "spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
    registry.add("spring.flyway.locations", () -> "classpath:db/migration/{vendor}");
    registry.add(
        "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type", () -> "TIMESTAMP");
  }

  private static String tempDbPath() {
    try {
      Path path = Files.createTempFile("qualityos-eval-store-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaEvalStore store;
  @Autowired private JdbcTemplate jdbc;

  @BeforeEach
  void clean() {
    jdbc.update("delete from eval_case_results");
    jdbc.update("delete from eval_runs");
    jdbc.update("delete from eval_cases");
    jdbc.update("delete from eval_datasets");
  }

  @Test
  @DisplayName("D6：dataset/case/run/result 完整往返")
  void roundTrip() {
    EvalDataset dataset =
        new EvalDataset("eds-1", "order", "golden", "1.0", EvalTaskType.TEST_CASE_GEN, "d", NOW);
    List<EvalCase> cases =
        List.of(
            new EvalCase(
                "ecs-1",
                "eds-1",
                "k1",
                "prompt",
                "{\"a\":1}",
                "{\"type\":\"object\"}",
                List.of("read_file"),
                List.of("shell"),
                List.of("ok"),
                "{\"rubric\":1}",
                100,
                1000L));
    store.saveDataset(dataset, cases);

    assertThat(store.findDataset("eds-1")).contains(dataset);
    assertThat(store.listDatasets("order")).containsExactly(dataset);
    EvalCase loaded = store.listCases("eds-1").get(0);
    assertThat(loaded.caseId()).isEqualTo("ecs-1");
    assertThat(loaded.requiredTools()).containsExactly("read_file");
    assertThat(loaded.expectedKeywords()).containsExactly("ok");

    EvalRun run =
        new EvalRun(
            "evr-1",
            "eds-1",
            "order",
            "fat",
            "AGENT",
            "qa",
            null,
            EvalGateStatus.GATE_PASSED,
            List.of("ok"),
            1,
            1,
            1.0,
            1.0,
            12.5,
            0,
            NOW,
            NOW);
    EvalCaseResult result =
        new EvalCaseResult(
            "ers-1", "evr-1", "ecs-1", "evc-1", true, 1.0, null, "SKIPPED", null, 1.0, true, true,
            0, 12, 100L, List.of());
    store.saveRun(run, List.of(result));

    assertThat(store.findRun("evr-1")).contains(run);
    EvalCaseResult stored = store.listResults("evr-1").get(0);
    assertThat(stored.resultId()).isEqualTo("ers-1");
    assertThat(stored.passed()).isTrue();
    assertThat(stored.totalTokens()).isEqualTo(12);
  }

  @Test
  @DisplayName("D5：同 datasetId 重导入被拒绝且已落库数据不被删除")
  void reimportSameDatasetIsRejectedWithoutDataLoss() {
    EvalDataset dataset =
        new EvalDataset("eds-1", "order", "golden", "1.0", EvalTaskType.RISK_GATE, null, NOW);
    List<EvalCase> cases =
        List.of(
            new EvalCase(
                "ecs-1", "eds-1", "k1", "prompt", null, null, List.of(), List.of(), List.of(), null,
                null, null));
    store.saveDataset(dataset, cases);
    store.saveRun(
        new EvalRun(
            "evr-1",
            "eds-1",
            "order",
            "fat",
            "AGENT",
            "qa",
            null,
            EvalGateStatus.GATE_PASSED,
            List.of(),
            1,
            1,
            1.0,
            1.0,
            1.0,
            0,
            NOW,
            NOW),
        List.of(
            new EvalCaseResult(
                "ers-1", "evr-1", "ecs-1", "evc-1", true, 1.0, null, "SKIPPED", null, 1.0, true,
                true, 0, 1, 1L, List.of())));

    assertThatThrownBy(() -> store.saveDataset(dataset, cases))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("不可覆盖");
    assertThat(store.listCases("eds-1")).hasSize(1);
    assertThat(store.listResults("evr-1")).hasSize(1);
  }

  @Test
  @DisplayName("D5：跨数据集复用同一 caseId 被拒绝，不能改写 dataset_id")
  void crossDatasetCaseIdOverwriteIsRejected() {
    store.saveDataset(
        new EvalDataset("eds-1", "order", "first", "1.0", EvalTaskType.RISK_GATE, null, NOW),
        List.of(
            new EvalCase(
                "ecs-shared",
                "eds-1",
                "k1",
                "prompt",
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                null)));

    EvalDataset second =
        new EvalDataset("eds-2", "order", "second", "1.0", EvalTaskType.RISK_GATE, null, NOW);
    List<EvalCase> hijack =
        List.of(
            new EvalCase(
                "ecs-shared",
                "eds-2",
                "k2",
                "prompt",
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                null));
    assertThatThrownBy(() -> store.saveDataset(second, hijack))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("不能跨数据集改写");
    assertThat(store.listCases("eds-1").get(0).datasetId()).isEqualTo("eds-1");
  }
}

package com.qualityos.storage.eval;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 重新导入已有评测结果的数据集时，用例主键和外键结果必须留下来。
 *
 * <p>SQLite 只有打开 foreign_keys 才拒绝删除仍被 {@code eval_case_results} 引用的用例。生产数据源同样打开该开关。
 */
@SpringBootTest(classes = StorageTestApplication.class)
class JpaEvalStoreReimportTest {

  private static final String DB_URL = "jdbc:sqlite:" + tempDbPath() + "?foreign_keys=on";
  private static final Instant NOW = Instant.parse("2026-12-30T01:00:00Z");
  private static final String DATASET_ID = "eds-reimport";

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
      Path path = Files.createTempFile("qualityos-eval-reimport-", ".db");
      path.toFile().deleteOnExit();
      return path.toAbsolutePath().toString();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Autowired private JpaEvalStore store;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("重新导入时保留已有结果的用例主键，并删除没有结果的旧用例")
  void reimportKeepsReferencedCasesAndResults() {
    assertThat(jdbcTemplate.queryForObject("pragma foreign_keys", Integer.class)).isEqualTo(1);

    EvalDataset dataset = dataset();
    store.saveDataset(
        dataset,
        List.of(
            evalCase("ecs-kept", "kept", "original prompt"),
            evalCase("ecs-history", "history", "historical prompt"),
            evalCase("ecs-dropped", "dropped", "unused prompt")));
    store.saveRun(
        evalRun(),
        List.of(result("ers-kept", "ecs-kept", 0.8), result("ers-history", "ecs-history", 0.4)));

    store.saveDataset(
        dataset,
        List.of(
            evalCase("ecs-new-kept", "kept", "updated prompt"),
            evalCase("ecs-added", "added", "brand new prompt")));

    List<EvalCase> cases = store.listCases(DATASET_ID);
    assertThat(cases).extracting(EvalCase::caseKey).containsExactly("added", "history", "kept");
    EvalCase kept =
        cases.stream().filter(row -> "kept".equals(row.caseKey())).findFirst().orElseThrow();
    assertThat(kept.caseId()).isEqualTo("ecs-kept");
    assertThat(kept.prompt()).isEqualTo("updated prompt");
    EvalCase history =
        cases.stream().filter(row -> "history".equals(row.caseKey())).findFirst().orElseThrow();
    assertThat(history.caseId()).isEqualTo("ecs-history");
    assertThat(history.prompt()).isEqualTo("historical prompt");
    assertThat(cases).noneMatch(row -> "dropped".equals(row.caseKey()));
    assertThat(cases).anyMatch(row -> "ecs-added".equals(row.caseId()));

    List<EvalCaseResult> results = store.listResults("evr-1");
    assertThat(results)
        .extracting(EvalCaseResult::resultId)
        .containsExactly("ers-history", "ers-kept");
    assertThat(results)
        .filteredOn(row -> "ers-kept".equals(row.resultId()))
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.caseId()).isEqualTo("ecs-kept");
              assertThat(row.deterministicScore()).isEqualTo(0.8);
              assertThat(row.finalScore()).isEqualTo(0.8);
            });
    assertThat(results)
        .filteredOn(row -> "ers-history".equals(row.resultId()))
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.caseId()).isEqualTo("ecs-history");
              assertThat(row.deterministicScore()).isEqualTo(0.4);
            });
    Integer linked =
        jdbcTemplate.queryForObject(
            "select count(*) from eval_case_results where case_id in ('ecs-kept', 'ecs-history')",
            Integer.class);
    assertThat(linked).isEqualTo(2);
  }

  private static EvalDataset dataset() {
    return new EvalDataset(
        DATASET_ID, "order", "golden", "1.0", EvalTaskType.TEST_CASE_GEN, "reimport", NOW);
  }

  private static EvalCase evalCase(String caseId, String caseKey, String prompt) {
    return new EvalCase(
        caseId,
        DATASET_ID,
        caseKey,
        prompt,
        null,
        "qa.test_cases.v1",
        List.of("read_file"),
        List.of("shell"),
        List.of(),
        null,
        100,
        1000L);
  }

  private static EvalRun evalRun() {
    return new EvalRun(
        "evr-1",
        DATASET_ID,
        "order",
        "local",
        "AGENT",
        "writer",
        null,
        EvalGateStatus.GATE_PASSED,
        List.of(),
        2,
        2,
        1.0,
        0.6,
        12.0,
        0,
        NOW,
        NOW);
  }

  private static EvalCaseResult result(String resultId, String caseId, double score) {
    return new EvalCaseResult(
        resultId,
        "evr-1",
        caseId,
        "child-" + caseId,
        true,
        score,
        null,
        "SKIPPED",
        null,
        score,
        true,
        true,
        0,
        12,
        30L,
        List.of());
  }
}

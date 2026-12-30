package com.qualityos.storage.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qualityos.core.eval.EvalCase;
import com.qualityos.core.eval.EvalCaseResult;
import com.qualityos.core.eval.EvalDataset;
import com.qualityos.core.eval.EvalDatasetStore;
import com.qualityos.core.eval.EvalGateStatus;
import com.qualityos.core.eval.EvalRun;
import com.qualityos.core.eval.EvalRunStore;
import com.qualityos.core.eval.EvalTaskType;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 评测集和评测运行的 JPA 实现。
 *
 * <p>不能声明为 final：Spring Boot 用 CGLIB 为 {@code @Transactional} 生成子类。
 */
@Repository
public class JpaEvalStore implements EvalDatasetStore, EvalRunStore {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

  private static final String EMPTY_LIST = "[]";

  private final EvalDatasetRepository datasets;

  private final EvalCaseRepository cases;

  private final EvalRunRepository runs;

  private final EvalCaseResultRepository results;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "确认误报：四个仓库是注入的共享协作者，本类不返回它们、也不暴露其内部集合。" + "撤销条件：新增暴露这些字段的 getter。")
  public JpaEvalStore(
      EvalDatasetRepository datasets,
      EvalCaseRepository cases,
      EvalRunRepository runs,
      EvalCaseResultRepository results) {
    this.datasets = datasets;
    this.cases = cases;
    this.runs = runs;
    this.results = results;
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void saveDataset(EvalDataset dataset, List<EvalCase> caseRows) {
    if (datasets.existsById(dataset.datasetId())) {
      throw new IllegalArgumentException("评测集不可覆盖：已存在 " + dataset.datasetId());
    }
    validateCaseRows(dataset.datasetId(), caseRows);
    EvalDatasetEntity entity = new EvalDatasetEntity();
    entity.setDatasetId(dataset.datasetId());
    entity.setProjectId(dataset.projectId());
    entity.setName(dataset.name());
    entity.setVersion(dataset.version());
    entity.setTaskType(dataset.taskType().name());
    entity.setDescription(dataset.description());
    entity.setCreatedAt(dataset.createdAt());
    datasets.save(entity);
    if (caseRows == null) {
      return;
    }
    for (EvalCase evalCase : caseRows) {
      cases.save(toCaseEntity(evalCase));
    }
  }

  /** 评测集不可变：题目 ID 必须归本评测集，且同一个 caseId 不能被另一个数据集复用/改写。 */
  private void validateCaseRows(String datasetId, List<EvalCase> caseRows) {
    if (caseRows == null) {
      return;
    }
    Set<String> seen = new HashSet<>();
    for (EvalCase evalCase : caseRows) {
      if (evalCase == null || evalCase.caseId() == null || evalCase.caseId().isBlank()) {
        throw new IllegalArgumentException("评测题 caseId 不能为空");
      }
      if (!datasetId.equals(evalCase.datasetId())) {
        throw new IllegalArgumentException("评测题 dataset_id 与评测集不一致：" + evalCase.caseId());
      }
      if (!seen.add(evalCase.caseId())) {
        throw new IllegalArgumentException("评测题 caseId 重复：" + evalCase.caseId());
      }
      if (cases.existsById(evalCase.caseId())) {
        throw new IllegalArgumentException("评测题 caseId 已存在，不能跨数据集改写：" + evalCase.caseId());
      }
    }
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<EvalDataset> findDataset(String datasetId) {
    return datasets.findById(datasetId).map(JpaEvalStore::toDataset);
  }

  @Override
  @Transactional(readOnly = true)
  public List<EvalDataset> listDatasets(String projectId) {
    List<EvalDataset> listed = new ArrayList<>();
    for (EvalDatasetEntity entity : datasets.findByProjectIdOrderByNameAsc(projectId)) {
      listed.add(toDataset(entity));
    }
    return List.copyOf(listed);
  }

  @Override
  @Transactional(readOnly = true)
  public List<EvalCase> listCases(String datasetId) {
    List<EvalCase> listed = new ArrayList<>();
    for (EvalCaseEntity entity : cases.findByDatasetIdOrderByCaseKeyAsc(datasetId)) {
      listed.add(toCase(entity));
    }
    return List.copyOf(listed);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void saveRun(EvalRun run, List<EvalCaseResult> caseResults) {
    EvalRunEntity entity = runs.findById(run.evalRunId()).orElseGet(EvalRunEntity::new);
    copyRun(run, entity);
    runs.save(entity);
    results.deleteByEvalRunId(run.evalRunId());
    results.flush();
    if (caseResults == null) {
      return;
    }
    for (EvalCaseResult result : caseResults) {
      results.save(toResultEntity(result));
    }
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<EvalRun> findRun(String evalRunId) {
    return runs.findById(evalRunId).map(JpaEvalStore::toRun);
  }

  @Override
  @Transactional(readOnly = true)
  public List<EvalCaseResult> listResults(String evalRunId) {
    List<EvalCaseResult> listed = new ArrayList<>();
    for (EvalCaseResultEntity entity : results.findByEvalRunIdOrderByCaseIdAsc(evalRunId)) {
      listed.add(toResult(entity));
    }
    return List.copyOf(listed);
  }

  private static void copyRun(EvalRun run, EvalRunEntity entity) {
    entity.setEvalRunId(run.evalRunId());
    entity.setDatasetId(run.datasetId());
    entity.setProjectId(run.projectId());
    entity.setEnv(run.env());
    entity.setTargetType(run.targetType());
    entity.setTargetName(run.targetName());
    entity.setBaselineEvalRunId(run.baselineEvalRunId());
    entity.setGateStatus(run.gateStatus().name());
    entity.setGateReasonsJson(writeList(run.gateReasons()));
    entity.setTotalCases(run.totalCases());
    entity.setPassedCases(run.passedCases());
    entity.setPassRate(run.passRate());
    entity.setAvgScore(run.avgScore());
    entity.setAvgTokens(run.avgTokens());
    entity.setForbiddenToolCount(run.forbiddenToolCount());
    entity.setStartedAt(run.startedAt());
    entity.setFinishedAt(run.finishedAt());
  }

  private static EvalCaseEntity toCaseEntity(EvalCase evalCase) {
    EvalCaseEntity entity = new EvalCaseEntity();
    entity.setCaseId(evalCase.caseId());
    entity.setDatasetId(evalCase.datasetId());
    entity.setCaseKey(evalCase.caseKey());
    entity.setPrompt(evalCase.prompt());
    entity.setContextJson(evalCase.contextJson());
    entity.setExpectedSchema(evalCase.expectedSchema());
    entity.setRequiredToolsJson(writeList(evalCase.requiredTools()));
    entity.setForbiddenToolsJson(writeList(evalCase.forbiddenTools()));
    entity.setExpectedKeywordsJson(writeList(evalCase.expectedKeywords()));
    entity.setRubricJson(evalCase.rubricJson());
    entity.setMaxTokens(evalCase.maxTokens());
    entity.setMaxLatencyMs(evalCase.maxLatencyMs());
    return entity;
  }

  private static EvalCaseResultEntity toResultEntity(EvalCaseResult result) {
    EvalCaseResultEntity entity = new EvalCaseResultEntity();
    entity.setResultId(result.resultId());
    entity.setEvalRunId(result.evalRunId());
    entity.setCaseId(result.caseId());
    entity.setChildRunId(result.childRunId());
    entity.setPassed(result.passed());
    entity.setDeterministicScore(result.deterministicScore());
    entity.setJudgeScore(result.judgeScore());
    entity.setJudgeStatus(result.judgeStatus());
    entity.setJudgeDetailsJson(result.judgeDetailsJson());
    entity.setFinalScore(result.finalScore());
    entity.setSchemaValid(result.schemaValid());
    entity.setRequiredToolsHit(result.requiredToolsHit());
    entity.setForbiddenToolViolations(result.forbiddenToolViolations());
    entity.setTotalTokens(result.totalTokens());
    entity.setDurationMs(result.durationMs());
    entity.setFailureReasonsJson(writeList(result.failureReasons()));
    return entity;
  }

  private static EvalDataset toDataset(EvalDatasetEntity entity) {
    return new EvalDataset(
        entity.getDatasetId(),
        entity.getProjectId(),
        entity.getName(),
        entity.getVersion(),
        EvalTaskType.valueOf(entity.getTaskType()),
        entity.getDescription(),
        entity.getCreatedAt());
  }

  private static EvalCase toCase(EvalCaseEntity entity) {
    return new EvalCase(
        entity.getCaseId(),
        entity.getDatasetId(),
        entity.getCaseKey(),
        entity.getPrompt(),
        entity.getContextJson(),
        entity.getExpectedSchema(),
        readList(entity.getCaseId(), entity.getRequiredToolsJson()),
        readList(entity.getCaseId(), entity.getForbiddenToolsJson()),
        readList(entity.getCaseId(), entity.getExpectedKeywordsJson()),
        entity.getRubricJson(),
        entity.getMaxTokens(),
        entity.getMaxLatencyMs());
  }

  private static EvalRun toRun(EvalRunEntity entity) {
    return new EvalRun(
        entity.getEvalRunId(),
        entity.getDatasetId(),
        entity.getProjectId(),
        entity.getEnv(),
        entity.getTargetType(),
        entity.getTargetName(),
        entity.getBaselineEvalRunId(),
        EvalGateStatus.valueOf(entity.getGateStatus()),
        readList(entity.getEvalRunId(), entity.getGateReasonsJson()),
        entity.getTotalCases(),
        entity.getPassedCases(),
        entity.getPassRate(),
        entity.getAvgScore(),
        entity.getAvgTokens(),
        entity.getForbiddenToolCount(),
        entity.getStartedAt(),
        entity.getFinishedAt());
  }

  private static EvalCaseResult toResult(EvalCaseResultEntity entity) {
    return new EvalCaseResult(
        entity.getResultId(),
        entity.getEvalRunId(),
        entity.getCaseId(),
        entity.getChildRunId(),
        entity.isPassed(),
        entity.getDeterministicScore(),
        entity.getJudgeScore(),
        entity.getJudgeStatus(),
        entity.getJudgeDetailsJson(),
        entity.getFinalScore(),
        entity.isSchemaValid(),
        entity.isRequiredToolsHit(),
        entity.getForbiddenToolViolations(),
        entity.getTotalTokens(),
        entity.getDurationMs(),
        readList(entity.getResultId(), entity.getFailureReasonsJson()));
  }

  private static String writeList(List<String> values) {
    try {
      return MAPPER.writeValueAsString(values == null ? List.of() : values);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("评测 JSON 数组无法序列化", e);
    }
  }

  private static List<String> readList(String rowId, String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    if (EMPTY_LIST.equals(json)) {
      return List.of();
    }
    try {
      List<String> values = MAPPER.readValue(json, STRING_LIST);
      return values == null ? List.of() : List.copyOf(values);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("评测 JSON 数组无法解析：id=" + safe(rowId), e);
    }
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}

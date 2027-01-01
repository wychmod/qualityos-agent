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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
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

  private static final int DEFAULT_RUN_LIMIT = 50;

  private static final int MAX_RUN_LIMIT = 200;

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
    EvalDatasetEntity entity =
        datasets.findById(dataset.datasetId()).orElseGet(EvalDatasetEntity::new);
    entity.setDatasetId(dataset.datasetId());
    entity.setProjectId(dataset.projectId());
    entity.setName(dataset.name());
    entity.setVersion(dataset.version());
    entity.setTaskType(dataset.taskType().name());
    entity.setDescription(dataset.description());
    entity.setCreatedAt(dataset.createdAt());
    datasets.save(entity);
    // 结果行的 case_id 外键指向用例主键。先整表删除再插入会在已有结果时回滚。
    // 同一 caseId 或 caseKey 复用原主键；没有结果、且这次导入不再包含的用例才删除。
    replaceCases(dataset.datasetId(), caseRows);
  }

  private void replaceCases(String datasetId, List<EvalCase> caseRows) {
    List<EvalCaseEntity> existing = cases.findByDatasetIdOrderByCaseKeyAsc(datasetId);
    Map<String, EvalCaseEntity> byId = indexById(existing);
    Map<String, EvalCaseEntity> byKey = indexByKey(existing);
    List<EvalCase> incoming = caseRows == null ? List.of() : caseRows;
    Set<String> claimed = new HashSet<>(incoming.size() + 1);
    List<EvalCaseEntity> matched = new ArrayList<>();
    List<EvalCase> sources = new ArrayList<>();
    List<EvalCase> inserts = new ArrayList<>();
    for (EvalCase evalCase : incoming) {
      EvalCaseEntity match = matchCase(evalCase, byId, byKey, claimed);
      if (match == null) {
        inserts.add(evalCase);
      } else {
        claimed.add(match.getCaseId());
        matched.add(match);
        sources.add(evalCase);
      }
    }
    deleteUnreferenced(existing, claimed);
    cases.flush();
    for (int index = 0; index < matched.size(); index++) {
      rewriteCase(datasetId, matched.get(index), sources.get(index));
    }
    for (EvalCase evalCase : inserts) {
      EvalCaseEntity created = toCaseEntity(evalCase);
      created.setDatasetId(datasetId);
      cases.save(created);
    }
  }

  private void deleteUnreferenced(List<EvalCaseEntity> existing, Set<String> claimed) {
    List<String> candidates = new ArrayList<>();
    for (EvalCaseEntity entity : existing) {
      if (!claimed.contains(entity.getCaseId())) {
        candidates.add(entity.getCaseId());
      }
    }
    if (candidates.isEmpty()) {
      return;
    }
    Set<String> referenced = new HashSet<>(results.findReferencedCaseIds(candidates));
    for (EvalCaseEntity entity : existing) {
      if (claimed.contains(entity.getCaseId()) || referenced.contains(entity.getCaseId())) {
        continue;
      }
      cases.delete(entity);
    }
  }

  private void rewriteCase(String datasetId, EvalCaseEntity entity, EvalCase source) {
    applyCase(source, entity);
    entity.setDatasetId(datasetId);
    cases.save(entity);
  }

  private static EvalCaseEntity matchCase(
      EvalCase evalCase,
      Map<String, EvalCaseEntity> byId,
      Map<String, EvalCaseEntity> byKey,
      Set<String> claimed) {
    EvalCaseEntity byCaseId = unclaimed(byId, evalCase.caseId(), claimed);
    if (byCaseId != null) {
      return byCaseId;
    }
    return unclaimed(byKey, evalCase.caseKey(), claimed);
  }

  private static EvalCaseEntity unclaimed(
      Map<String, EvalCaseEntity> index, String key, Set<String> claimed) {
    if (key == null || key.isBlank()) {
      return null;
    }
    EvalCaseEntity entity = index.get(key);
    if (entity == null || claimed.contains(entity.getCaseId())) {
      return null;
    }
    return entity;
  }

  private static Map<String, EvalCaseEntity> indexById(List<EvalCaseEntity> existing) {
    Map<String, EvalCaseEntity> byId = new HashMap<>(existing.size() + 1);
    for (EvalCaseEntity entity : existing) {
      byId.put(entity.getCaseId(), entity);
    }
    return byId;
  }

  private static Map<String, EvalCaseEntity> indexByKey(List<EvalCaseEntity> existing) {
    Map<String, EvalCaseEntity> byKey = new HashMap<>(existing.size() + 1);
    for (EvalCaseEntity entity : existing) {
      byKey.put(entity.getCaseKey(), entity);
    }
    return byKey;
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

  @Override
  @Transactional(readOnly = true)
  public List<EvalRun> listRuns(String projectId, String env, String datasetId, int limit) {
    int bounded = limit <= 0 ? DEFAULT_RUN_LIMIT : Math.min(limit, MAX_RUN_LIMIT);
    PageRequest page = PageRequest.of(0, bounded);
    List<EvalRunEntity> rows =
        (datasetId == null || datasetId.isBlank())
            ? runs.findByProjectIdAndEnvOrderByStartedAtDesc(projectId, env, page)
            : runs.findByProjectIdAndEnvAndDatasetIdOrderByStartedAtDesc(
                projectId, env, datasetId.trim(), page);
    List<EvalRun> listed = new ArrayList<>(rows.size());
    for (EvalRunEntity entity : rows) {
      listed.add(toRun(entity));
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
    applyCase(evalCase, entity);
    return entity;
  }

  private static void applyCase(EvalCase evalCase, EvalCaseEntity entity) {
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

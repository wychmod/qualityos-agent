package com.qualityos.storage.eval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** eval_runs 行。 */
@Entity
@Table(name = "eval_runs")
public class EvalRunEntity {

  @Id
  @Column(name = "eval_run_id", length = 64)
  private String evalRunId;

  @Column(name = "dataset_id", nullable = false, length = 64)
  private String datasetId;

  @Column(name = "project_id", nullable = false, length = 64)
  private String projectId;

  @Column(name = "env", nullable = false, length = 32)
  private String env;

  @Column(name = "target_type", nullable = false, length = 32)
  private String targetType;

  @Column(name = "target_name", nullable = false, length = 128)
  private String targetName;

  @Column(name = "baseline_eval_run_id", length = 64)
  private String baselineEvalRunId;

  @Column(name = "gate_status", nullable = false, length = 32)
  private String gateStatus;

  @Column(name = "gate_reasons_json", nullable = false)
  private String gateReasonsJson;

  @Column(name = "total_cases", nullable = false)
  private int totalCases;

  @Column(name = "passed_cases", nullable = false)
  private int passedCases;

  @Column(name = "pass_rate", nullable = false)
  private double passRate;

  @Column(name = "avg_score", nullable = false)
  private double avgScore;

  @Column(name = "avg_tokens", nullable = false)
  private double avgTokens;

  @Column(name = "forbidden_tool_count", nullable = false)
  private int forbiddenToolCount;

  @Column(name = "started_at", nullable = false)
  private Instant startedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  protected EvalRunEntity() {}

  String getEvalRunId() {
    return evalRunId;
  }

  void setEvalRunId(String evalRunId) {
    this.evalRunId = evalRunId;
  }

  String getDatasetId() {
    return datasetId;
  }

  void setDatasetId(String datasetId) {
    this.datasetId = datasetId;
  }

  String getProjectId() {
    return projectId;
  }

  void setProjectId(String projectId) {
    this.projectId = projectId;
  }

  String getEnv() {
    return env;
  }

  void setEnv(String env) {
    this.env = env;
  }

  String getTargetType() {
    return targetType;
  }

  void setTargetType(String targetType) {
    this.targetType = targetType;
  }

  String getTargetName() {
    return targetName;
  }

  void setTargetName(String targetName) {
    this.targetName = targetName;
  }

  String getBaselineEvalRunId() {
    return baselineEvalRunId;
  }

  void setBaselineEvalRunId(String baselineEvalRunId) {
    this.baselineEvalRunId = baselineEvalRunId;
  }

  String getGateStatus() {
    return gateStatus;
  }

  void setGateStatus(String gateStatus) {
    this.gateStatus = gateStatus;
  }

  String getGateReasonsJson() {
    return gateReasonsJson;
  }

  void setGateReasonsJson(String gateReasonsJson) {
    this.gateReasonsJson = gateReasonsJson;
  }

  int getTotalCases() {
    return totalCases;
  }

  void setTotalCases(int totalCases) {
    this.totalCases = totalCases;
  }

  int getPassedCases() {
    return passedCases;
  }

  void setPassedCases(int passedCases) {
    this.passedCases = passedCases;
  }

  double getPassRate() {
    return passRate;
  }

  void setPassRate(double passRate) {
    this.passRate = passRate;
  }

  double getAvgScore() {
    return avgScore;
  }

  void setAvgScore(double avgScore) {
    this.avgScore = avgScore;
  }

  double getAvgTokens() {
    return avgTokens;
  }

  void setAvgTokens(double avgTokens) {
    this.avgTokens = avgTokens;
  }

  int getForbiddenToolCount() {
    return forbiddenToolCount;
  }

  void setForbiddenToolCount(int forbiddenToolCount) {
    this.forbiddenToolCount = forbiddenToolCount;
  }

  Instant getStartedAt() {
    return startedAt;
  }

  void setStartedAt(Instant startedAt) {
    this.startedAt = startedAt;
  }

  Instant getFinishedAt() {
    return finishedAt;
  }

  void setFinishedAt(Instant finishedAt) {
    this.finishedAt = finishedAt;
  }
}

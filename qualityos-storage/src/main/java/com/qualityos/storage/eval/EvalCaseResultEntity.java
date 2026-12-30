package com.qualityos.storage.eval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** eval_case_results 行。 */
@Entity
@Table(name = "eval_case_results")
public class EvalCaseResultEntity {

  @Id
  @Column(name = "result_id", length = 64)
  private String resultId;

  @Column(name = "eval_run_id", nullable = false, length = 64)
  private String evalRunId;

  @Column(name = "case_id", nullable = false, length = 64)
  private String caseId;

  @Column(name = "child_run_id", length = 64)
  private String childRunId;

  @Column(name = "passed", nullable = false)
  private boolean passed;

  @Column(name = "deterministic_score", nullable = false)
  private double deterministicScore;

  @Column(name = "judge_score")
  private Double judgeScore;

  @Column(name = "judge_status", nullable = false, length = 32)
  private String judgeStatus;

  @Column(name = "judge_details_json")
  private String judgeDetailsJson;

  @Column(name = "final_score", nullable = false)
  private double finalScore;

  @Column(name = "schema_valid", nullable = false)
  private boolean schemaValid;

  @Column(name = "required_tools_hit", nullable = false)
  private boolean requiredToolsHit;

  @Column(name = "forbidden_tool_violations", nullable = false)
  private int forbiddenToolViolations;

  @Column(name = "total_tokens", nullable = false)
  private int totalTokens;

  @Column(name = "duration_ms", nullable = false)
  private long durationMs;

  @Column(name = "failure_reasons_json", nullable = false)
  private String failureReasonsJson;

  protected EvalCaseResultEntity() {}

  String getResultId() {
    return resultId;
  }

  void setResultId(String resultId) {
    this.resultId = resultId;
  }

  String getEvalRunId() {
    return evalRunId;
  }

  void setEvalRunId(String evalRunId) {
    this.evalRunId = evalRunId;
  }

  String getCaseId() {
    return caseId;
  }

  void setCaseId(String caseId) {
    this.caseId = caseId;
  }

  String getChildRunId() {
    return childRunId;
  }

  void setChildRunId(String childRunId) {
    this.childRunId = childRunId;
  }

  boolean isPassed() {
    return passed;
  }

  void setPassed(boolean passed) {
    this.passed = passed;
  }

  double getDeterministicScore() {
    return deterministicScore;
  }

  void setDeterministicScore(double deterministicScore) {
    this.deterministicScore = deterministicScore;
  }

  Double getJudgeScore() {
    return judgeScore;
  }

  void setJudgeScore(Double judgeScore) {
    this.judgeScore = judgeScore;
  }

  String getJudgeStatus() {
    return judgeStatus;
  }

  void setJudgeStatus(String judgeStatus) {
    this.judgeStatus = judgeStatus;
  }

  String getJudgeDetailsJson() {
    return judgeDetailsJson;
  }

  void setJudgeDetailsJson(String judgeDetailsJson) {
    this.judgeDetailsJson = judgeDetailsJson;
  }

  double getFinalScore() {
    return finalScore;
  }

  void setFinalScore(double finalScore) {
    this.finalScore = finalScore;
  }

  boolean isSchemaValid() {
    return schemaValid;
  }

  void setSchemaValid(boolean schemaValid) {
    this.schemaValid = schemaValid;
  }

  boolean isRequiredToolsHit() {
    return requiredToolsHit;
  }

  void setRequiredToolsHit(boolean requiredToolsHit) {
    this.requiredToolsHit = requiredToolsHit;
  }

  int getForbiddenToolViolations() {
    return forbiddenToolViolations;
  }

  void setForbiddenToolViolations(int forbiddenToolViolations) {
    this.forbiddenToolViolations = forbiddenToolViolations;
  }

  int getTotalTokens() {
    return totalTokens;
  }

  void setTotalTokens(int totalTokens) {
    this.totalTokens = totalTokens;
  }

  long getDurationMs() {
    return durationMs;
  }

  void setDurationMs(long durationMs) {
    this.durationMs = durationMs;
  }

  String getFailureReasonsJson() {
    return failureReasonsJson;
  }

  void setFailureReasonsJson(String failureReasonsJson) {
    this.failureReasonsJson = failureReasonsJson;
  }
}

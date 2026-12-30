package com.qualityos.storage.eval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** eval_cases 行。工具名单以 JSON 数组文本保存。 */
@Entity
@Table(name = "eval_cases")
public class EvalCaseEntity {

  @Id
  @Column(name = "case_id", length = 64)
  private String caseId;

  @Column(name = "dataset_id", nullable = false, length = 64)
  private String datasetId;

  @Column(name = "case_key", nullable = false, length = 128)
  private String caseKey;

  @Column(name = "prompt", nullable = false)
  private String prompt;

  @Column(name = "context_json")
  private String contextJson;

  @Column(name = "expected_schema", length = 128)
  private String expectedSchema;

  @Column(name = "required_tools_json", nullable = false)
  private String requiredToolsJson;

  @Column(name = "forbidden_tools_json", nullable = false)
  private String forbiddenToolsJson;

  @Column(name = "expected_keywords_json", nullable = false)
  private String expectedKeywordsJson;

  @Column(name = "rubric_json")
  private String rubricJson;

  @Column(name = "max_tokens")
  private Integer maxTokens;

  @Column(name = "max_latency_ms")
  private Long maxLatencyMs;

  protected EvalCaseEntity() {}

  String getCaseId() {
    return caseId;
  }

  void setCaseId(String caseId) {
    this.caseId = caseId;
  }

  String getDatasetId() {
    return datasetId;
  }

  void setDatasetId(String datasetId) {
    this.datasetId = datasetId;
  }

  String getCaseKey() {
    return caseKey;
  }

  void setCaseKey(String caseKey) {
    this.caseKey = caseKey;
  }

  String getPrompt() {
    return prompt;
  }

  void setPrompt(String prompt) {
    this.prompt = prompt;
  }

  String getContextJson() {
    return contextJson;
  }

  void setContextJson(String contextJson) {
    this.contextJson = contextJson;
  }

  String getExpectedSchema() {
    return expectedSchema;
  }

  void setExpectedSchema(String expectedSchema) {
    this.expectedSchema = expectedSchema;
  }

  String getRequiredToolsJson() {
    return requiredToolsJson;
  }

  void setRequiredToolsJson(String requiredToolsJson) {
    this.requiredToolsJson = requiredToolsJson;
  }

  String getForbiddenToolsJson() {
    return forbiddenToolsJson;
  }

  void setForbiddenToolsJson(String forbiddenToolsJson) {
    this.forbiddenToolsJson = forbiddenToolsJson;
  }

  String getExpectedKeywordsJson() {
    return expectedKeywordsJson;
  }

  void setExpectedKeywordsJson(String expectedKeywordsJson) {
    this.expectedKeywordsJson = expectedKeywordsJson;
  }

  String getRubricJson() {
    return rubricJson;
  }

  void setRubricJson(String rubricJson) {
    this.rubricJson = rubricJson;
  }

  Integer getMaxTokens() {
    return maxTokens;
  }

  void setMaxTokens(Integer maxTokens) {
    this.maxTokens = maxTokens;
  }

  Long getMaxLatencyMs() {
    return maxLatencyMs;
  }

  void setMaxLatencyMs(Long maxLatencyMs) {
    this.maxLatencyMs = maxLatencyMs;
  }
}
